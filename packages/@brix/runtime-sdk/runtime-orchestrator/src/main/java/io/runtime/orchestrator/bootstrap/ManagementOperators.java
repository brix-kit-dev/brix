/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.security.NoSuchAlgorithmException;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.Context;
import org.apache.catalina.authenticator.BasicAuthenticator;
import org.apache.catalina.realm.GenericPrincipal;
import org.apache.catalina.realm.MessageDigestCredentialHandler;
import org.apache.catalina.realm.RealmBase;
import org.apache.tomcat.util.descriptor.web.LoginConfig;
import org.apache.tomcat.util.descriptor.web.SecurityCollection;
import org.apache.tomcat.util.descriptor.web.SecurityConstraint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;

import io.runtime.orchestrator.outbox.MessageOperators;

/**
 * Has the management port take a change from the host's operators only, each with a key of their own (root
 * BRX-RS-SECURITY-001; standard-link plan §11.1, item 3 of the 22, D399): a place on the network that reaches the port
 * is no reason to trust a call, and the audit says which operator it was.
 *
 * <p>Tomcat asks for the key itself, by HTTP Basic, before any filter runs and before anything of the request's body is
 * read. A {@code GET}, {@code HEAD} or {@code OPTIONS} changes nothing and needs no key: health checks and Prometheus
 * come without one. {@code brix.runtime-shell.operators} names each operator with the SHA-256 of the key, never the key
 * itself. That is enough for a key made at random, as the guide has it made, and not for a password somebody thought
 * of. A host that names nobody takes no change. The log has the operators' names once at the start, and one line for each
 * call with a key that is not right.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
final class ManagementOperators implements WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> {

    private static final Logger log = LoggerFactory.getLogger(ManagementOperators.class);
    private static final List<String> READING = List.of("GET", "HEAD", "OPTIONS");

    private final Map<String, String> keys;

    /**
     * Creates the customizer.
     *
     * @param keys the SHA-256 of each operator's key in hex, by the operator's name
     */
    ManagementOperators(Map<String, String> keys) {
        this.keys = keys;
    }

    @Override
    public void customize(ConfigurableTomcatWebServerFactory factory) {
        factory.addContextCustomizers(this::customize);
        if (keys.isEmpty()) {
            log.warn("event=management.operators names=[]: brix.runtime-shell.operators names nobody, so nobody can "
                + "replay, discard or send a message again");
        } else {
            log.info("event=management.operators names={}", keys.keySet());
        }
    }

    private void customize(Context context) {
        SecurityConstraint changes = constraint(SecurityCollection::addOmittedMethod);
        changes.addAuthRole(MessageOperators.ROLE);
        context.addSecurityRole(MessageOperators.ROLE);
        context.addConstraint(changes);
        // Reading is open on purpose. Tomcat logs an ERROR for each method that no constraint names.
        context.addConstraint(constraint(SecurityCollection::addMethod));
        context.setRealm(new Keys(keys));
        context.setLoginConfig(new LoginConfig(HttpServletRequest.BASIC_AUTH, "Brix operators", null, null));
        context.getPipeline().addValve(new BasicAuthenticator());
    }

    /** A constraint on every path, for the methods that only read or for all others. */
    private static SecurityConstraint constraint(BiConsumer<SecurityCollection, String> reading) {
        SecurityCollection requests = new SecurityCollection();
        requests.addPatternDecoded("/*");
        READING.forEach(method -> reading.accept(requests, method));
        SecurityConstraint constraint = new SecurityConstraint();
        constraint.addCollection(requests);
        return constraint;
    }

    /** The operators as Tomcat looks them up. */
    private static final class Keys extends RealmBase {

        private final Map<String, String> keys;

        Keys(Map<String, String> keys) {
            this.keys = Map.copyOf(keys);
            MessageDigestCredentialHandler sha256 = new MessageDigestCredentialHandler();
            try {
                sha256.setAlgorithm("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("Every JVM has SHA-256", impossible);
            }
            setCredentialHandler(sha256);
        }

        @Override
        public Principal authenticate(String operator, String key) {
            Principal known = super.authenticate(operator, key);
            if (known == null) {
                // A name that is no operator's stays out of the log: somebody may have typed the key there.
                log.warn("event=management.key_refused operator={}",
                    operator != null && keys.containsKey(operator) ? operator : "(none of this host's)");
            }
            return known;
        }

        @Override
        protected String getPassword(String operator) {
            return keys.get(operator);
        }

        @Override
        protected Principal getPrincipal(String operator) {
            return new GenericPrincipal(operator, List.of(MessageOperators.ROLE));
        }
    }
}
