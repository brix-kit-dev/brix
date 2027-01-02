/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Runtime Shell bootstrap configuration properties.
 *
 * <p>These properties describe Host composition requirements without putting
 * plugin lifecycle logic into Host source code.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
@ConfigurationProperties(prefix = "brix.runtime-shell")
public class RuntimeShellBootstrapProperties implements InitializingBean {

    private static final String OPERATORS = "brix.runtime-shell.operators";
    private static final Pattern OPERATOR = Pattern.compile("([A-Za-z0-9][A-Za-z0-9._@-]{0,99}):([0-9A-Fa-f]{64})");

    /**
     * Composition-required backend plugin ids.
     */
    private List<String> requiredPlugins = new ArrayList<>();
    private List<String> requiredOperationalModules = new ArrayList<>();
    private HostMode hostMode = HostMode.EMBEDDED;
    private int fatalExitCode = 70;

    /**
     * Maximum endpoint handling duration in milliseconds: the deadline of timeout policy {@code endpoint-default} and
     * the cap on the others.
     */
    private long endpointDeadlineMillis = 30000;

    /**
     * The other endpoint limits (standard-link plan L7.5).
     */
    private Endpoints endpoints = new Endpoints();

    /**
     * How long the body of a request to the host may be, when the host reads it as a stream; reading a longer one
     * fails, and an endpoint answers 413 (the endpoint guide says what a Spring controller answers). The servlet
     * container has limits of its own for forms sent with POST and for multipart bodies.
     */
    private DataSize maxRequestBodySize = DataSize.ofMegabytes(1);

    /**
     * How long the host waits, in all, for the body of a request to it, and for what a call left of a body to drop it;
     * a body that has not come in that time fails, and an endpoint answers 408 (the endpoint guide says what a Spring
     * controller answers, and what Tomcat does with a form or a multipart body it reads itself). No single wait for the
     * next bytes of a body is longer either.
     */
    private Duration requestBodyTimeout = Duration.ofSeconds(30);

    /**
     * The proxies whose word the host takes for a caller's address, in {@code X-Forwarded-For}, and for the scheme it
     * used, in {@code X-Forwarded-Proto}: IP addresses, or ranges such as {@code 10.1.2.0/24}. Nobody's unless it names
     * one, so behind a proxy that it does not name all callers count as one: for the limits on requests and failed
     * logins, in login records and in audits.
     */
    private List<String> trustedProxies = new ArrayList<>();

    /**
     * Who may change something through the management port, such as replay or discard a parked message: each operator as
     * {@code <name>:<SHA-256 of the operator's key, in hex>}. The name goes into the audit. Nobody unless it names one.
     */
    private List<String> operators = new ArrayList<>();

    /**
     * Returns required plugin ids.
     *
     * @return required plugin ids
     */
    public List<String> getRequiredPlugins() {
        return requiredPlugins;
    }

    /**
     * Sets required plugin ids.
     *
     * @param requiredPlugins required plugin ids
     */
    public void setRequiredPlugins(List<String> requiredPlugins) {
        this.requiredPlugins = requiredPlugins != null ? requiredPlugins : new ArrayList<>();
    }

    /**
     * Returns Composition-required platform operational module ids.
     *
     * @return required operational module ids
     */
    public List<String> getRequiredOperationalModules() {
        return requiredOperationalModules;
    }

    /**
     * Sets Composition-required platform operational module ids.
     *
     * @param requiredOperationalModules required operational module ids
     */
    public void setRequiredOperationalModules(List<String> requiredOperationalModules) {
        this.requiredOperationalModules = requiredOperationalModules != null
            ? requiredOperationalModules
            : new ArrayList<>();
    }

    /**
     * Returns the Host execution mode.
     *
     * @return Host mode
     */
    public HostMode getHostMode() {
        return hostMode;
    }

    /**
     * Sets the Host execution mode.
     *
     * @param hostMode Host mode
     */
    public void setHostMode(HostMode hostMode) {
        this.hostMode = hostMode;
    }

    /**
     * Returns the non-zero Standalone/Local fatal exit code.
     *
     * @return fatal exit code
     */
    public int getFatalExitCode() {
        return fatalExitCode;
    }

    /**
     * Sets the Standalone/Local fatal exit code.
     *
     * @param fatalExitCode exit code, from 1 to 255
     */
    public void setFatalExitCode(int fatalExitCode) {
        this.fatalExitCode = fatalExitCode;
    }

    /**
     * Returns maximum endpoint handling duration.
     *
     * @return endpoint deadline in milliseconds
     */
    public long getEndpointDeadlineMillis() {
        return endpointDeadlineMillis;
    }

    /**
     * Sets maximum endpoint handling duration.
     *
     * @param endpointDeadlineMillis endpoint deadline in milliseconds
     */
    public void setEndpointDeadlineMillis(long endpointDeadlineMillis) {
        this.endpointDeadlineMillis = endpointDeadlineMillis;
    }

    /**
     * Returns the other endpoint limits.
     * @return the limits under {@code brix.runtime-shell.endpoints}
     */
    public Endpoints getEndpoints() {
        return endpoints;
    }

    /**
     * Sets the other endpoint limits.
     * @param endpoints the limits under {@code brix.runtime-shell.endpoints}
     */
    public void setEndpoints(Endpoints endpoints) {
        this.endpoints = endpoints;
    }

    /**
     * Returns how long the body of a request to the host may be.
     * @return the limit
     */
    public DataSize getMaxRequestBodySize() {
        return maxRequestBodySize;
    }

    /**
     * Sets how long the body of a request to the host may be.
     * @param maxRequestBodySize the limit, at least 1 byte
     */
    public void setMaxRequestBodySize(DataSize maxRequestBodySize) {
        this.maxRequestBodySize = maxRequestBodySize;
    }

    /**
     * Returns how long the host waits for the body of a request to it, in all.
     * @return the time
     */
    public Duration getRequestBodyTimeout() {
        return requestBodyTimeout;
    }

    /**
     * Sets how long the host waits for the body of a request to it, in all.
     * @param requestBodyTimeout the time, at least a millisecond
     */
    public void setRequestBodyTimeout(Duration requestBodyTimeout) {
        this.requestBodyTimeout = requestBodyTimeout;
    }

    /**
     * Returns the proxies whose word the host takes for a caller's address.
     * @return IP addresses or ranges of them
     */
    public List<String> getTrustedProxies() {
        return trustedProxies;
    }

    /**
     * Sets the proxies whose word the host takes for a caller's address.
     * @param trustedProxies IP addresses or ranges of them
     */
    public void setTrustedProxies(List<String> trustedProxies) {
        this.trustedProxies = trustedProxies != null ? trustedProxies : new ArrayList<>();
    }

    /**
     * Returns who may change something through the management port.
     *
     * @return the operators, each with the SHA-256 of their key
     */
    public List<String> getOperators() {
        return operators;
    }

    /**
     * Sets who may change something through the management port.
     *
     * @param operators the operators, each as {@code <name>:<SHA-256 of the key in hex>}
     */
    public void setOperators(List<String> operators) {
        this.operators = operators != null ? operators : new ArrayList<>();
    }

    /**
     * Stops a host whose operators cannot be right before any of its ports takes a call: Spring sets up the management
     * port only after the host's own.
     */
    @Override
    public void afterPropertiesSet() {
        operatorKeys();
    }

    /**
     * Returns the operators these properties name. What is wrong with an entry is said without the entry: somebody may
     * have written the key.
     *
     * @return the SHA-256 of each operator's key, by the operator's name
     * @throws IllegalArgumentException when an entry is not of the form, or names an operator or has a key once more
     */
    Map<String, String> operatorKeys() {
        Map<String, String> keys = new LinkedHashMap<>();
        Map<String, Integer> places = new HashMap<>();
        for (int place = 1; place <= operators.size(); place++) {
            Matcher entry = OPERATOR.matcher(operators.get(place - 1).trim());
            if (!entry.matches()) {
                throw new IllegalArgumentException("Entry " + place + " of " + OPERATORS
                    + " is not <name>:<SHA-256 of the key, 64 hexadecimal digits>");
            }
            if (keys.put(entry.group(1), entry.group(2)) != null) {
                throw new IllegalArgumentException(OPERATORS + " names the operator '" + entry.group(1) + "' twice");
            }
            Integer other = places.put(entry.group(2).toLowerCase(Locale.ROOT), place);
            if (other != null) {
                throw new IllegalArgumentException("Entries " + other + " and " + place + " of " + OPERATORS
                    + " have the same key: the audit could not tell the two operators apart");
            }
        }
        return keys;
    }

    /**
     * Returns the endpoint limits these properties describe.
     * @return the deadlines of the three timeout policies, the per-endpoint concurrency, and how long ago at most a
     *     platform administrator or somebody of a tenant's staff has proven who they are where an endpoint asks for it
     * @throws IllegalArgumentException when a deadline is not positive or exceeds the endpoint deadline, or one of
     *     these times is shorter than a minute
     */
    public io.runtime.orchestrator.endpoint.EndpointPolicies.Limits endpointLimits() {
        java.time.Duration cap = java.time.Duration.ofMillis(endpointDeadlineMillis);
        io.runtime.orchestrator.endpoint.EndpointPolicies.Limits defaults =
            io.runtime.orchestrator.endpoint.EndpointPolicies.Limits.defaults(cap);
        Endpoints configured = endpoints != null ? endpoints : new Endpoints();
        return new io.runtime.orchestrator.endpoint.EndpointPolicies.Limits(cap,
            configured.getInteractiveRead() != null ? configured.getInteractiveRead() : defaults.interactiveRead(),
            configured.getInteractiveWrite() != null ? configured.getInteractiveWrite() : defaults.interactiveWrite(),
            configured.getConcurrency() != null ? configured.getConcurrency() : defaults.concurrency(),
            configured.getPlatformStepUp() != null ? configured.getPlatformStepUp() : defaults.platformStepUp(),
            configured.getStaffStepUp() != null ? configured.getStaffStepUp() : defaults.staffStepUp());
    }

    /**
     * Endpoint limits under {@code brix.runtime-shell.endpoints} (standard-link plan L7.5).
     */
    public static class Endpoints {

        /** The deadline of timeout policy {@code interactive-read}; 10 s, or the endpoint deadline if shorter. */
        private java.time.Duration interactiveRead;

        /** The deadline of timeout policy {@code interactive-write}; 15 s, or the endpoint deadline if shorter. */
        private java.time.Duration interactiveWrite;

        /** How many calls each endpoint runs at once; 64. */
        private Integer concurrency;

        /** The length of step-up policy {@code platform-step-up}; 5 minutes, at least one. */
        private java.time.Duration platformStepUp;

        /** The length of step-up policy {@code staff-step-up}; 15 minutes, at least one. */
        private java.time.Duration staffStepUp;

        /**
         * Returns the deadline of {@code interactive-read}.
         * @return the deadline, or {@code null} for the default
         */
        public java.time.Duration getInteractiveRead() {
            return interactiveRead;
        }

        /**
         * Sets the deadline of {@code interactive-read}.
         * @param interactiveRead the deadline
         */
        public void setInteractiveRead(java.time.Duration interactiveRead) {
            this.interactiveRead = interactiveRead;
        }

        /**
         * Returns the deadline of {@code interactive-write}.
         * @return the deadline, or {@code null} for the default
         */
        public java.time.Duration getInteractiveWrite() {
            return interactiveWrite;
        }

        /**
         * Sets the deadline of {@code interactive-write}.
         * @param interactiveWrite the deadline
         */
        public void setInteractiveWrite(java.time.Duration interactiveWrite) {
            this.interactiveWrite = interactiveWrite;
        }

        /**
         * Returns how many calls each endpoint runs at once.
         * @return the limit, or {@code null} for the default
         */
        public Integer getConcurrency() {
            return concurrency;
        }

        /**
         * Sets how many calls each endpoint runs at once.
         * @param concurrency the limit
         */
        public void setConcurrency(Integer concurrency) {
            this.concurrency = concurrency;
        }

        /**
         * Returns how long ago at most a platform administrator has used their passkey where an endpoint asks for it.
         * @return the time, or {@code null} for the default
         */
        public java.time.Duration getPlatformStepUp() {
            return platformStepUp;
        }

        /**
         * Sets how long ago at most a platform administrator has used their passkey where an endpoint asks for it.
         * @param platformStepUp the time
         */
        public void setPlatformStepUp(java.time.Duration platformStepUp) {
            this.platformStepUp = platformStepUp;
        }

        /**
         * Returns how long ago at most the staff of a tenant have proven who they are where an endpoint asks for it.
         * @return the time, or {@code null} for the default
         */
        public java.time.Duration getStaffStepUp() {
            return staffStepUp;
        }

        /**
         * Sets how long ago at most the staff of a tenant have proven who they are where an endpoint asks for it.
         * @param staffStepUp the time
         */
        public void setStaffStepUp(java.time.Duration staffStepUp) {
            this.staffStepUp = staffStepUp;
        }
    }

    /**
     * Supported Host process ownership modes.
     */
    public enum HostMode {
        /** Standalone process owned by the Runtime Shell wrapper. */
        STANDALONE,
        /** Embedded container whose owner observes the fatal future. */
        EMBEDDED,
        /** Local developer process with Standalone fatal semantics. */
        LOCAL
    }
}
