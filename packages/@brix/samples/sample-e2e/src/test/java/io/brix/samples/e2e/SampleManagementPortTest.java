/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointAutoConfiguration;
import org.springframework.boot.health.autoconfigure.contributor.HealthContributorAutoConfiguration;
import org.springframework.boot.health.autoconfigure.registry.HealthContributorRegistryAutoConfiguration;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.servlet.autoconfigure.actuate.web.ServletManagementContextAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.tomcat.autoconfigure.actuate.web.server.TomcatServletManagementContextAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.actuate.endpoint.web.WebMvcHealthEndpointExtensionAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.runtime.orchestrator.bootstrap.RequestBodyAutoConfiguration;
import io.runtime.orchestrator.outbox.OutboxEndpoint;

/**
 * What a management port of the host's own takes, and from whom (standard-link plan §11.1, item 3 of the 22, D399):
 * a real Tomcat that Spring Boot has set up for it, with the endpoint for parked messages behind it. This host has no
 * message, so an operator's action ends at 404, and no Runtime Shell, whose settings the port needs all the same.
 */
@ExtendWith(OutputCaptureExtension.class)
class SampleManagementPortTest {

    private static final String PARKED = "/actuator/outbox/event-1";
    /** {@code printf %s the-key-of-alice | sha256sum}. */
    private static final String KEY = "the-key-of-alice";
    private static final String HASH = "c56afa272807529f1103b55a4419e3c9770a6782759bfedfaeffe2eecbfbfae5";
    private static final String REASON = "{\"reason\":\"broker fixed\"}";
    private static final String ALICE = "alice:" + HASH;

    @Test
    void onlyAnOperatorChangesSomethingAndAnybodyReads() throws IOException {
        try (Host host = new Host(false, ALICE)) {
            assertEquals("200", host.call("GET /actuator/outbox", null, 0, ""));
            for (String refused : new String[] {null, "alice:another-key", "bob:" + KEY, "alice:" + HASH}) {
                assertEquals("401", host.call("POST " + PARKED, refused, REASON.length(), REASON), refused);
                assertEquals("401", host.call("DELETE " + PARKED + "?reason=why", refused, 0, ""), refused);
            }
            assertEquals("404", host.call("POST " + PARKED, "alice:" + KEY, REASON.length(), REASON));
            assertEquals("404", host.call("DELETE " + PARKED + "?reason=why", "alice:" + KEY, 0, ""));
            assertEquals("400", host.call("DELETE " + PARKED, "alice:" + KEY, 0, ""));
        }
    }

    @Test
    void theBodyOfACallComesAfterItsKeyAndIsShort() throws IOException {
        try (Host host = new Host(false, ALICE)) {
            assertEquals("401", host.call("POST " + PARKED, null, 1_000_000, ""));
            assertEquals("408", host.call("POST " + PARKED, "alice:" + KEY, 50, "{\"reason\":\"slow"));
            String tooLong = "{\"reason\":\"" + "x".repeat(16 * 1024) + "\"}";
            assertEquals("400", host.call("POST " + PARKED, "alice:" + KEY, tooLong.length(), tooLong));
            assertEquals("400", host.call("GET /actuator/outbox", null, tooLong.length(), tooLong), "anybody's");
        }
    }

    @Test
    void theEndpointsOnTheHostsOwnPortTakeNoChange() throws IOException {
        try (Host host = new Host(true, ALICE)) {
            assertEquals("200", host.call("GET /actuator/outbox", null, 0, ""));
            assertEquals("401", host.call("DELETE " + PARKED + "?reason=why", "alice:" + KEY, 0, ""));
        }
    }

    @Test
    void theirBodiesAreShortOnThatPortToo() throws IOException {
        // Point 4d of the 22: the second path is the one that a host with a management port gives its platform's probes.
        String longest = "{\"a\":\"" + "x".repeat(16 * 1024 - 8) + "\"}";
        try (Host host = new Host(true, ALICE)) {
            for (String anybodys : new String[] {"GET /actuator/outbox", "GET /live"}) {
                assertEquals("200", host.call(anybodys, null, longest.length(), longest), anybodys);
                assertEquals("413", host.call(anybodys, null, longest.length() + 1, longest + " "), anybodys);
            }
        }
    }

    @Test
    void theLogNamesTheOperatorsWhenTheHostStarts(CapturedOutput output) {
        try (Host host = new Host(false, ALICE)) {
            assertEquals(1, output.getAll().split("event=management.operators names=\\[alice]", -1).length - 1);
            assertFalse(output.getAll().contains(HASH));
        }
        try (Host host = new Host(false, "")) {
            assertTrue(output.getAll().lines().anyMatch(line -> line.contains(" WARN ")
                && line.contains("event=management.operators names=[]")));
        }
        // Tomcat logs one for methods that no constraint names, unless it is told that reading is open on purpose. Other
        // threads than this one may be of a host that an earlier class of this JVM has left.
        assertEquals(List.of(), output.getAll().lines()
            .filter(line -> line.contains(" ERROR ") && line.contains(" " + Thread.currentThread().getName() + "] "))
            .toList());
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class, JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
        EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class, ManagementContextAutoConfiguration.class,
        ServletManagementContextAutoConfiguration.class, TomcatServletManagementContextAutoConfiguration.class,
        HealthContributorAutoConfiguration.class, HealthContributorRegistryAutoConfiguration.class,
        HealthEndpointAutoConfiguration.class, WebMvcHealthEndpointExtensionAutoConfiguration.class,
        RequestBodyAutoConfiguration.class})
    static class Managed {

        @Bean
        OutboxEndpoint outboxes() {
            return new OutboxEndpoint(() -> Map::of, () -> operation -> { }, Duration.ofDays(14), Clock.systemUTC());
        }
    }

    /** A host on ports of this machine that nobody uses. */
    private static final class Host implements AutoCloseable {

        private final ConfigurableApplicationContext context;
        private final int port;

        Host(boolean onePort, String operators) {
            SpringApplication application = new SpringApplication(Managed.class);
            application.setRegisterShutdownHook(false);
            context = application.run("--server.port=0", "--server.shutdown=immediate",
                onePort ? "--management.server.ssl.enabled=false" : "--management.server.port=0",
                "--management.endpoints.web.exposure.include=outbox,health",
                "--management.endpoint.outbox.access=unrestricted",
                "--management.endpoint.health.group.live.include=ping",
                "--management.endpoint.health.group.live.additional-path=server:/live",
                "--brix.runtime-shell.operators=" + operators, "--brix.runtime-shell.request-body-timeout=1s");
            port = context.getEnvironment().getProperty(onePort ? "local.server.port" : "local.management.port",
                Integer.class);
        }

        /** The status that the host answers to a call that sends this much of its body and goes on waiting. */
        String call(String request, String credentials, int length, String sent) throws IOException {
            try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), port)) {
                caller.setSoTimeout(10_000);
                caller.getOutputStream().write((request + " HTTP/1.1\r\nHost: host\r\nContent-Type: application/json\r\n"
                    + (credentials == null ? "" : "Authorization: Basic " + Base64.getEncoder()
                        .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)) + "\r\n")
                    + "Content-Length: " + length + "\r\n\r\n" + sent).getBytes(StandardCharsets.UTF_8));
                return new BufferedReader(new InputStreamReader(caller.getInputStream(), StandardCharsets.US_ASCII))
                    .readLine().split(" ")[1];
            }
        }

        @Override
        public void close() {
            context.close();
        }
    }
}
