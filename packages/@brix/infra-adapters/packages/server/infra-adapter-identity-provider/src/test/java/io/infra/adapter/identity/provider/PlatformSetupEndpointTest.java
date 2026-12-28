/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.identity.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.actuate.endpoint.web.WebEndpointResponse;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

import io.infra.adapter.identity.provider.management.PlatformSetupEndpoint;
import io.infra.adapter.identity.provider.management.PlatformSetupEndpoint.Answer;
import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;

/** An operator has a setup link sent to a platform administrator (identity-auth BRX-IA-RECOVERY-001, third way). */
@ExtendWith(OutputCaptureExtension.class)
class PlatformSetupEndpointTest {

    private static final String EMAIL = "admin@example.test";
    private static final String WHY = "lost the phone, ticket 4711";
    private static final String HOW = "met in person";

    private final TestCapabilities.FakeIdentities identities = new TestCapabilities.FakeIdentities();
    private final PlatformSetupEndpoint endpoint = new PlatformSetupEndpoint(identities);

    @Test
    void theLinkIsSentAndTheOperatorIsToldNoMore() {
        assertEquals("200 true null", answered(endpoint.send(EMAIL, WHY, HOW, known("alice", true))));
        assertEquals(List.of(new OperatorSetupRequest(EMAIL, "alice", WHY, HOW)), identities.operatorRequests);
    }

    @Test
    void onlyAnOperatorMayAsk() {
        for (SecurityContext nobody : Arrays.asList(null, SecurityContext.NONE, known("member-2001", false),
                known("", true))) {
            assertEquals("401 false PLATFORM_SETUP_OPERATOR_UNAUTHENTICATED",
                answered(endpoint.send(EMAIL, WHY, HOW, nobody)));
        }
        assertEquals(List.of(), identities.operatorRequests);
    }

    @Test
    void whatIsMissingOrCannotBeRecordedIsNamed() {
        for (String odd : Arrays.asList(null, "", " ", "write to bob@example.test")) {
            assertRefused(endpoint.send(EMAIL, odd, HOW, known("alice", true)), "reason ");
            assertRefused(endpoint.send(EMAIL, WHY, odd, known("alice", true)), "confirmation ");
        }
        for (String odd : Arrays.asList(null, "", " ")) {
            assertRefused(endpoint.send(odd, WHY, HOW, known("alice", true)), "email ");
        }
        assertEquals(List.of(), identities.operatorRequests);
    }

    @Test
    void nobodyToSetUpIsSaid() {
        assertEquals("404 false PLATFORM_ADMIN_NOT_FOUND",
            answered(endpoint.send("nobody@example.test", WHY, HOW, known("alice", true))));
    }

    /** The audit or the mail server is down: the same call may be made again, as often as it takes. */
    @Test
    void whatCannotBeRecordedOrSentIsSaid() {
        identities.unavailable = true;
        for (int call = 0; call < 3; call++) {
            assertEquals("503 false PLATFORM_SETUP_UNAVAILABLE",
                answered(endpoint.send(EMAIL, WHY, HOW, known("alice", true))));
        }
        identities.unavailable = false;
        assertEquals("200 true null", answered(endpoint.send(EMAIL, WHY, HOW, known("alice", true))));
    }

    /** Whoever reads the answer, the log or the audit finds the same request in the other two. */
    @Test
    void theAnswerTheLogAndTheAuditHaveOneTrace(CapturedOutput output) {
        List<String> answered = new ArrayList<>();
        for (String became : List.of("sent", "refused", "failed")) {
            identities.unavailable = became.equals("failed");
            answered.add(endpoint.send(became.equals("refused") ? "nobody@example.test" : EMAIL, WHY, HOW,
                known("alice", true)).getBody().traceId());
            assertTrue(output.getAll().contains("event=identity.platform_setup_link." + became
                + " operator=alice trace=" + answered.get(answered.size() - 1)), became);
        }

        assertEquals(answered, identities.setupTraces);
        assertEquals(3, answered.stream().distinct().filter(trace -> trace.matches("[0-9a-f]{32}")).count());
        assertNull(MDC.get("traceId"));
        assertFalse(output.getAll().contains("@example.test"));
    }

    /** Each holds a connection to the database for as long as the mail server takes to answer. */
    @Test
    void onlyTwoAreSentAtATime() throws Exception {
        CountDownLatch both = new CountDownLatch(2);
        CountDownLatch mailServer = new CountDownLatch(1);
        identities.whileALinkIsAskedFor = () -> {
            both.countDown();
            try {
                mailServer.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        ExecutorService operators = Executors.newFixedThreadPool(2);
        try {
            Callable<String> sending = () -> answered(endpoint.send(EMAIL, WHY, HOW, known("alice", true)));
            List<Future<String>> first = List.of(operators.submit(sending), operators.submit(sending));
            assertTrue(both.await(20, TimeUnit.SECONDS));
            assertEquals("429 false PLATFORM_SETUP_BUSY",
                answered(endpoint.send(EMAIL, WHY, HOW, known("bob", true))));
            mailServer.countDown();
            for (Future<String> answer : first) {
                assertEquals("200 true null", answer.get(20, TimeUnit.SECONDS));
            }
            assertEquals("200 true null", sending.call());
        } finally {
            mailServer.countDown();
            operators.shutdownNow();
        }
    }

    /** By default it is not there, whatever the host shows; a host opens it on purpose, on its management port. */
    @Test
    void aHostOpensItOnPurpose() throws Exception {
        for (String access : List.of("none", "unrestricted")) {
            try (ConfigurableApplicationContext host = new SpringApplication(Host.class).run("--server.port=0",
                    "--management.server.port=0", "--management.endpoints.web.exposure.include=*",
                    "--brix.identity-provider.enabled=true", "--brix.identity-provider.issuer=http://localhost:28299",
                    access.equals("none") ? "--spring.main.banner-mode=off"
                        : "--management.endpoint.platformsetup.access=" + access)) {
                HttpResponse<String> answer = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                    "http://localhost:" + host.getEnvironment().getProperty("local.management.port")
                        + "/actuator/platformsetup")).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"" + EMAIL + "\"}")).build(),
                    HttpResponse.BodyHandlers.ofString());
                assertEquals(access.equals("none") ? 404 : 401, answer.statusCode(), answer.body());
            }
        }
    }

    private static void assertRefused(WebEndpointResponse<Answer> answer, String names) {
        assertEquals("400 false PLATFORM_SETUP_REQUEST_INVALID", answered(answer));
        assertTrue(answer.getBody().message().startsWith(names), answer.getBody().message());
    }

    private static String answered(WebEndpointResponse<Answer> answer) {
        return answer.getStatus() + " " + answer.getBody().sent() + " " + answer.getBody().errorCode();
    }

    /** Whom the management port has authenticated, and whether as an operator. */
    private static SecurityContext known(String name, boolean operator) {
        return new SecurityContext() {
            @Override
            public Principal getPrincipal() {
                return () -> name;
            }

            @Override
            public boolean isUserInRole(String role) {
                return operator && "brix-operator".equals(role);
            }
        };
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import(TestCapabilities.class)
    static class Host {
    }
}
