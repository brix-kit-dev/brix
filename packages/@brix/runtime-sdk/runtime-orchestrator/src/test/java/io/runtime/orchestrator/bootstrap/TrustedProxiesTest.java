/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Whose word the host takes for a caller's address (standard-link plan §11.1, point 45c-5, D290; root
 * BRX-RS-SECURITY-001): nobody's unless the host names its proxies, and theirs alone then. Each host here is a real
 * Tomcat that Spring Boot has set up, and its servlet answers what the host takes for the caller's address and scheme.
 */
class TrustedProxiesTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final String CALLER = "203.0.113.9";

    @Test
    void aCallerThatReachesTheHostDirectlyDoesNotNameItsOwnAddress() throws Exception {
        try (Host host = new Host()) {
            assertEquals(LOOPBACK + " http", host.call("X-Forwarded-For", CALLER, "X-Forwarded-Proto", "https"));
        }
        // Spring Boot turns the forwarded headers on by itself on Kubernetes, and takes every private address's word.
        try (Host host = new Host("spring.main.cloud-platform=kubernetes")) {
            assertEquals(LOOPBACK + " http", host.call("X-Forwarded-For", CALLER, "X-Forwarded-Proto", "https"));
        }
        // A host with a proxy that this caller does not come through.
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=198.51.100.7")) {
            assertEquals(LOOPBACK + " http", host.call("X-Forwarded-For", CALLER, "X-Forwarded-Proto", "https"));
        }
    }

    @Test
    void aTrustedProxyNamesTheCaller() throws Exception {
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=198.51.100.7, 127.0.0.1, 2001:db8::/32")) {
            assertEquals(CALLER + " https", host.call("X-Forwarded-For", CALLER, "X-Forwarded-Proto", "https"));
            // What the caller itself wrote stands left of what the proxy added.
            assertEquals(CALLER + " http", host.call("X-Forwarded-For", "192.0.2.1, " + CALLER));
            assertEquals(CALLER + " http", host.call("X-Forwarded-For", "192.0.2.1", "X-Forwarded-For", CALLER));
            // Through a second proxy of the host's, over IPv6 too.
            assertEquals(CALLER + " http", host.call("X-Forwarded-For", CALLER + ", 198.51.100.7, 2001:db8::7"));
            assertEquals("2001:db9::1 http", host.call("X-Forwarded-For", "2001:db9::1"));
            // A proxy that takes calls over IPv4 and IPv6 on one socket writes the IPv4 addresses so.
            assertEquals(CALLER + " http", host.call("X-Forwarded-For", CALLER + ",::ffff:198.51.100.7"));
            assertEquals(CALLER + " http", host.call("X-Forwarded-For", "::ffff:" + CALLER));
            // Nothing but the header of the standard proxies counts, and a proxy that adds none is the caller.
            assertEquals(LOOPBACK + " http", host.call("X-Real-IP", CALLER));
            assertEquals(LOOPBACK + " http", host.call());
        }
    }

    @Test
    void whatIsNoAddressIsNotTakenForOne() throws Exception {
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=127.0.0.1")) {
            // Some proxies add the port, which would make every connection a caller of its own; a name would be looked up.
            for (String notAnAddress : new String[] {CALLER + ":50001", "[2001:db9::1]:50001", "unknown", "localhost",
                    "1.2.3", "999.1.1.1", "x".repeat(500), ""}) {
                assertEquals(LOOPBACK + " http", host.call("X-Forwarded-For", notAnAddress), notAnAddress);
            }
        }
    }

    @Test
    void theLogNamesTheOneThatWasNotTakenAtItsWordOnce() throws Exception {
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=198.51.100.7"); Log log = new Log()) {
            host.call();
            assertEquals(List.of(), log.events());
            host.call("X-Forwarded-For", CALLER);
            host.call("X-Forwarded-For", CALLER);
            assertEquals(List.of("event=request.forwarded_for_ignored peer=127.0.0.1"), log.events());
        }
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=127.0.0.1"); Log log = new Log()) {
            // An asynchronous request passes Tomcat's valves twice, the second time with its caller's address: the caller
            // is no proxy that the operator has to name.
            assertEquals(CALLER + " http", host.get("/later", "X-Forwarded-For", "192.0.2.1, " + CALLER));
            assertEquals(List.of(), log.events());
            host.call("X-Forwarded-For", CALLER + ":50001");
            host.call("X-Forwarded-For", CALLER + ":50002");
            assertEquals(List.of("event=request.forwarded_for_unreadable proxy=127.0.0.1"), log.events());
        }
    }

    @Test
    void aHostThatWouldTrustTheWrongOnesDoesNotStart() {
        for (String wrong : new String[] {"proxy.example.test", "127.0.0.1:8080", "10.0.0.0/33", "0.0.0.0/0", "::/0",
                "10.0.0.0/", "10\\.0\\.0\\.1"}) {
            assertRefused("brix.runtime-shell.trusted-proxies=127.0.0.1," + wrong, "'" + wrong + "'");
        }
        // Spring Boot's own settings take the word of every private address, or of everybody.
        assertRefused("server.forward-headers-strategy=native", "server.forward-headers-strategy");
        assertRefused("server.forward-headers-strategy=FRAMEWORK", "server.forward-headers-strategy");
        assertRefused("server.tomcat.remoteip.remote-ip-header=X-Forwarded-For", "server.tomcat.remoteip.remote-ip-header");
        assertRefused("server.tomcat.remoteip.protocol-header=X-Forwarded-Proto", "server.tomcat.remoteip.protocol-header");
    }

    @Test
    void aHostMayLeaveTheListEmptyAndSpringBootsSettingOff() throws Exception {
        try (Host host = new Host("brix.runtime-shell.trusted-proxies=", "server.forward-headers-strategy=none")) {
            assertEquals(LOOPBACK + " http", host.call("X-Forwarded-For", CALLER));
        }
    }

    private static void assertRefused(String setting, String named) {
        Throwable failure = assertThrows(Exception.class, () -> new Host(setting).close(), setting);
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        assertTrue(messages.toString().contains(named)
            && messages.toString().contains("brix.runtime-shell.trusted-proxies"), messages.toString());
    }

    /** A host on Tomcat, as Spring Boot and the runtime set it up. */
    private static final class Host implements AutoCloseable {

        private final ConfigurableApplicationContext context;
        private final HttpClient client = HttpClient.newHttpClient();

        Host(String... settings) {
            String[] arguments = new String[settings.length + 2];
            for (int i = 0; i < settings.length; i++) {
                arguments[i] = "--" + settings[i];
            }
            arguments[settings.length] = "--server.port=0";
            arguments[settings.length + 1] = "--server.address=" + LOOPBACK;
            SpringApplication application = new SpringApplication(WhoCalls.class);
            application.setRegisterShutdownHook(false);
            context = application.run(arguments);
        }

        String call(String... headers) throws IOException, InterruptedException {
            return get("/", headers);
        }

        String get(String path, String... headers) throws IOException, InterruptedException {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + LOOPBACK + ":" + port + path));
            for (int i = 0; i < headers.length; i += 2) {
                request.header(headers[i], headers[i + 1]);
            }
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString()).body();
        }

        @Override
        public void close() {
            context.close();
        }
    }

    /** What the host logs about its proxies, from the moment the host is up: Spring Boot sets logging up anew before. */
    private static final class Log implements AutoCloseable {

        private final Logger logger = (Logger) LoggerFactory.getLogger(TrustedProxies.class);
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        Log() {
            appender.start();
            logger.addAppender(appender);
        }

        List<String> events() {
            return appender.list.stream().map(event -> event.getFormattedMessage().split(": ")[0]).toList();
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    @EnableConfigurationProperties(RuntimeShellBootstrapProperties.class)
    @Import(RuntimeShellBootstrapAutoConfiguration.RuntimeShellTomcatConfiguration.class)
    static class WhoCalls {

        @Bean
        ServletRegistrationBean<HttpServlet> whoCalls() {
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    if (request.getDispatcherType() == DispatcherType.REQUEST && "/later".equals(request.getRequestURI())) {
                        request.startAsync().dispatch();
                        return;
                    }
                    String address = InetAddress.getByName(request.getRemoteAddr()).getHostAddress();
                    response.getWriter().write((address.contains(":") ? request.getRemoteAddr() : address) + " "
                        + request.getScheme());
                }
            }, "/");
        }
    }
}
