/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.identity.provider.management;

import java.security.Principal;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.actuate.endpoint.Access;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;

import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;

/**
 * Lets an operator of the host have a setup link sent to a platform administrator (identity-auth
 * {@code BRX-IA-RECOVERY-001}): for one who has neither a passkey nor a recovery code left, or never had one.
 *
 * <p>The operator says why and how they made sure of the person, and both go into the platform audit with the
 * operator's name. The link goes to the administrator's registered mailbox; the answer only says that it was sent.</p>
 *
 * <p>It is on the management port, where the runtime knows the operators by their keys, and only on a host that opens
 * it with {@code management.endpoint.platformsetup.access}, or all its endpoints by default.</p>
 */
@WebEndpoint(id = "platformsetup", defaultAccess = Access.NONE)
public final class PlatformSetupEndpoint {

    /** Nobody asked whom the management port knows as an operator. */
    static final String UNAUTHENTICATED = "PLATFORM_SETUP_OPERATOR_UNAUTHENTICATED";
    /** Something is missing in the request, or cannot be recorded. */
    static final String INVALID = "PLATFORM_SETUP_REQUEST_INVALID";
    /** Nobody with this mail address may set up as a platform administrator. */
    static final String NOT_FOUND = "PLATFORM_ADMIN_NOT_FOUND";
    /** Others are being sent just now. */
    static final String BUSY = "PLATFORM_SETUP_BUSY";
    /** The audit record, the mail or the commit did not work out; the same call may be made again. */
    static final String UNAVAILABLE = "PLATFORM_SETUP_UNAVAILABLE";

    /** The role that the runtime gives an operator on the management port. */
    private static final String OPERATOR = "brix-operator";
    /** Where the log has the trace of a request; the identity Owner takes it from there for the audit. */
    private static final String TRACE_ID = "traceId";
    /** Each may hold a connection to the database until the mail server has answered. */
    private static final int AT_A_TIME = 2;
    private static final Logger log = LoggerFactory.getLogger(PlatformSetupEndpoint.class);

    private final IdentityAccountCapability identities;
    private final Semaphore places = new Semaphore(AT_A_TIME);

    /**
     * Creates the endpoint.
     *
     * @param identities the identity Owner, which records the request and sends the link
     */
    public PlatformSetupEndpoint(IdentityAccountCapability identities) {
        this.identities = Objects.requireNonNull(identities, "identities must not be null");
    }

    /**
     * Has a link sent. It takes the place of the links of before; what the administrator signs in with works until
     * the new setup is completed.
     *
     * @param email the administrator's registered mail address
     * @param reason why they have to set up again
     * @param confirmation how the operator made sure, by another way than that mailbox, that this is what the
     *        administrator wants and that the mailbox is still theirs
     * @param security who asks: whom the management port has authenticated
     * @return whether a link was sent: 401 without an operator, 400 when something is missing, 404 when there is
     *         nobody to set up, 429 while others are being sent, 503 when it could not be recorded or sent
     */
    @WriteOperation
    public WebEndpointResponse<Answer> send(@Nullable String email, @Nullable String reason,
                                            @Nullable String confirmation, SecurityContext security) {
        Principal operator = security == null ? null : security.getPrincipal();
        if (operator == null || operator.getName() == null || operator.getName().isBlank()
                || !security.isUserInRole(OPERATOR)) {
            return refused(401, UNAUTHENTICATED, "this takes the key of an operator, on the management port");
        }
        OperatorSetupRequest request;
        try {
            request = new OperatorSetupRequest(email, operator.getName(), reason, confirmation);
        } catch (IllegalArgumentException invalid) {
            return refused(400, INVALID, invalid.getMessage());
        }
        if (!places.tryAcquire()) {
            return refused(429, BUSY, "others are being sent just now; call again in a minute");
        }
        String trace = UUID.randomUUID().toString().replace("-", "");
        MDC.put(TRACE_ID, trace);
        try {
            boolean sent = identities.sendPlatformSetupLink(request);
            log.info("event=identity.platform_setup_link.{} operator={} trace={}", sent ? "sent" : "refused",
                    request.operator(), trace);
            return sent
                    ? new WebEndpointResponse<>(new Answer(true, null, null, trace))
                    : refused(404, NOT_FOUND, "no platform administrator who may set up has this mail address; the "
                            + "log of the host says why", trace);
        } catch (RuntimeException failure) {
            log.error("event=identity.platform_setup_link.failed operator={} trace={}", request.operator(), trace,
                    failure);
            // An answer of the database or of the mail server may have been lost, so this is not "nothing was sent".
            return refused(503, UNAVAILABLE, "it did not work out, and the log of the host says why; call again, and "
                    + "if a mail came all the same, only the newest one counts", trace);
        } finally {
            MDC.remove(TRACE_ID);
            places.release();
        }
    }

    private static WebEndpointResponse<Answer> refused(int status, String errorCode, String message) {
        return refused(status, errorCode, message, null);
    }

    private static WebEndpointResponse<Answer> refused(int status, String errorCode, String message, String trace) {
        return new WebEndpointResponse<>(new Answer(false, errorCode, message, trace), status);
    }

    /**
     * What the operator hears; it has nothing of the link.
     *
     * @param sent whether a link was sent
     * @param errorCode why none was, or {@code null}
     * @param message the same in words, or {@code null}
     * @param traceId finds the request in the log and in the audit; {@code null} when it did not get that far
     */
    public record Answer(boolean sent, @Nullable String errorCode, @Nullable String message,
                         @Nullable String traceId) {
    }
}
