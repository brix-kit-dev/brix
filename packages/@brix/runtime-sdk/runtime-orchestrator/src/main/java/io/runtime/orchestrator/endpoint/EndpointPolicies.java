/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * The platform's deadline and isolation policies for HTTP endpoints (root BRX-RS-MANIFEST-018, MANIFEST-022,
 * RESILIENCE-001; standard-link plan L7.5, D60). An endpoint names its deadline in {@code timeout.policyRef}; a name
 * the runtime does not know, or none, stops the host at startup (D300).
 * <ul>
 *   <li>{@value #TIMEOUT_DEFAULT}: the host's endpoint deadline, which also caps the other two;</li>
 *   <li>{@value #TIMEOUT_INTERACTIVE_READ}: a read a person waits for, 10 seconds unless the host sets another;</li>
 *   <li>{@value #TIMEOUT_INTERACTIVE_WRITE}: a write a person waits for, 15 seconds unless the host sets another.</li>
 * </ul>
 * <p>Each endpoint runs at most {@link Limits#concurrency()} calls at once, 64 unless the host sets another; one more
 * is answered 503 {@code endpoint.rejected} at once. Quotas per tenant or per caller belong to the entry gateway.</p>
 * <p>An endpoint whose results the runtime replays names how long they are kept in
 * {@code idempotency.retentionPolicyRef}: {@value #RETENTION_DAY}, for now the only name (standard-link plan point 10a;
 * idempotency design D73, changed by D300).</p>
 * <p>An endpoint that asks its caller to have proven lately who they are names how lately in
 * {@code authentication.stepUp.maxAgePolicyRef} (root BRX-RS-SECURITY-015): {@value #STEP_UP_PLATFORM}, for a platform
 * administrator, 5 minutes unless the host sets another, or {@value #STEP_UP_STAFF}, for the staff of a tenant, 15
 * minutes unless the host sets another (identity-auth §12).</p>
 * <p>A name the runtime does not know, or none, stops the host at startup.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class EndpointPolicies {

    /** The host's endpoint deadline. */
    public static final String TIMEOUT_DEFAULT = "endpoint-default";

    /** A read a person waits for. */
    public static final String TIMEOUT_INTERACTIVE_READ = "interactive-read";

    /** A write a person waits for. */
    public static final String TIMEOUT_INTERACTIVE_WRITE = "interactive-write";

    /** Keeps an endpoint's result for a day. */
    public static final String RETENTION_DAY = "idempotency-24h";

    /** How long ago at most a platform administrator has used their passkey. */
    public static final String STEP_UP_PLATFORM = "platform-step-up";

    /** How long ago at most somebody of a tenant's staff has signed in or confirmed who they are. */
    public static final String STEP_UP_STAFF = "staff-step-up";

    private static final Duration RETENTION = Duration.ofHours(24);

    private static final Set<String> TIMEOUTS =
        Set.of(TIMEOUT_DEFAULT, TIMEOUT_INTERACTIVE_READ, TIMEOUT_INTERACTIVE_WRITE);

    private EndpointPolicies() {
    }

    /**
     * Checks a declared timeout policy.
     *
     * @param policyRef the declared {@code timeout.policyRef}
     * @return the policy
     * @throws IllegalArgumentException when the runtime does not know it
     */
    public static String timeout(String policyRef) {
        if (policyRef == null || !TIMEOUTS.contains(policyRef)) {
            throw new IllegalArgumentException("unknown endpoint timeout policy '" + policyRef + "'; the runtime knows "
                + TIMEOUT_DEFAULT + ", " + TIMEOUT_INTERACTIVE_READ + " and " + TIMEOUT_INTERACTIVE_WRITE);
        }
        return policyRef;
    }

    /**
     * Returns how long a declared retention policy keeps an endpoint's results.
     *
     * @param policyRef the declared {@code idempotency.retentionPolicyRef}
     * @return how long
     * @throws IllegalArgumentException when the runtime does not know it
     */
    public static Duration retention(String policyRef) {
        if (!RETENTION_DAY.equals(policyRef)) {
            throw new IllegalArgumentException("unknown endpoint retention policy '" + policyRef
                + "'; the runtime knows " + RETENTION_DAY);
        }
        return RETENTION;
    }

    /**
     * Checks a declared step-up policy.
     *
     * @param policyRef the declared {@code authentication.stepUp.maxAgePolicyRef}
     * @return the policy
     * @throws IllegalArgumentException when the runtime does not know it
     */
    static String stepUp(String policyRef) {
        if (!STEP_UP_PLATFORM.equals(policyRef) && !STEP_UP_STAFF.equals(policyRef)) {
            throw new IllegalArgumentException("unknown endpoint step-up policy '" + policyRef + "'; the runtime knows "
                + STEP_UP_PLATFORM + " and " + STEP_UP_STAFF);
        }
        return policyRef;
    }

    /**
     * The host's limits on endpoints.
     *
     * @param maxDeadline the deadline of {@value #TIMEOUT_DEFAULT}, and the cap on the others
     * @param interactiveRead the deadline of {@value #TIMEOUT_INTERACTIVE_READ}
     * @param interactiveWrite the deadline of {@value #TIMEOUT_INTERACTIVE_WRITE}
     * @param concurrency how many calls each endpoint runs at once
     * @param platformStepUp how long ago at most the caller of an endpoint with {@value #STEP_UP_PLATFORM} has proven
     *        who they are
     * @param staffStepUp the same for {@value #STEP_UP_STAFF}
     */
    public record Limits(Duration maxDeadline, Duration interactiveRead, Duration interactiveWrite, int concurrency,
            Duration platformStepUp, Duration staffStepUp) {

        /** Whoever has just proven who they are needs the time to do what they were asked it for. */
        private static final Duration SHORTEST_STEP_UP = Duration.ofMinutes(1);

        /**
         * Checks the limits.
         */
        public Limits {
            requirePositive(maxDeadline, "maxDeadline");
            requirePositive(interactiveRead, "interactiveRead");
            requirePositive(interactiveWrite, "interactiveWrite");
            requireWithin(interactiveRead, maxDeadline, "interactiveRead");
            requireWithin(interactiveWrite, maxDeadline, "interactiveWrite");
            if (concurrency < 1) {
                throw new IllegalArgumentException("concurrency must be at least 1");
            }
            requireStepUp(platformStepUp, "platformStepUp");
            requireStepUp(staffStepUp, "staffStepUp");
        }

        /**
         * Returns the defaults under the host's endpoint deadline.
         *
         * @param maxDeadline the host's endpoint deadline
         * @return interactive reads 10 s and writes 15 s, each no longer than the deadline, 64 calls at once, and where
         *         an endpoint asks for a recent proof, a platform administrator's of at most 5 minutes ago and that of a
         *         tenant's staff of at most 15
         */
        public static Limits defaults(Duration maxDeadline) {
            requirePositive(maxDeadline, "maxDeadline");
            return new Limits(maxDeadline, atMost(Duration.ofSeconds(10), maxDeadline),
                atMost(Duration.ofSeconds(15), maxDeadline), 64, Duration.ofMinutes(5), Duration.ofMinutes(15));
        }

        /**
         * Returns the deadline of a policy.
         *
         * @param policy a policy {@link EndpointPolicies#timeout(String)} accepted
         * @return how long a call may take
         */
        public Duration deadline(String policy) {
            return switch (timeout(policy)) {
                case TIMEOUT_INTERACTIVE_READ -> interactiveRead;
                case TIMEOUT_INTERACTIVE_WRITE -> interactiveWrite;
                default -> maxDeadline;
            };
        }

        /**
         * Returns how long ago at most the caller has proven who they are.
         *
         * @param policy a policy {@link EndpointPolicies#stepUp(String)} accepted
         * @return how long ago
         */
        Duration maxAge(String policy) {
            return STEP_UP_STAFF.equals(stepUp(policy)) ? staffStepUp : platformStepUp;
        }

        private static void requireStepUp(Duration value, String name) {
            if (value == null || value.compareTo(SHORTEST_STEP_UP) < 0) {
                throw new IllegalArgumentException(name + " must be at least " + SHORTEST_STEP_UP + ", not " + value);
            }
        }

        private static Duration atMost(Duration value, Duration cap) {
            return value.compareTo(cap) <= 0 ? value : cap;
        }

        private static void requirePositive(Duration value, String name) {
            Objects.requireNonNull(value, name + " must not be null");
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
        }

        private static void requireWithin(Duration value, Duration cap, String name) {
            if (value.compareTo(cap) > 0) {
                throw new IllegalArgumentException(name + " must not exceed the endpoint deadline " + cap);
            }
        }
    }
}
