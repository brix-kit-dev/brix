/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Who may change something through a management port (standard-link plan §11.1, item 3 of the 22, D399; root
 * BRX-RS-SECURITY-001): the operators the host names, each with a key of their own, and nobody else. The port here is a
 * real Tomcat, and its servlet answers whom the port takes the caller for.
 */
class ManagementOperatorsTest {

    @Test
    void anOperatorChangesSomethingUnderTheirOwnName() throws IOException {
        String bob = entry("bob", "key-of-bob");
        try (Port port = new Port(entry("alice", "key-of-alice") + ", bob:" + bob.substring(4).toUpperCase(Locale.ROOT))) {
            for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
                assertEquals("200 alice", port.call(method, "alice", "key-of-alice"), method);
            }
            assertEquals("200 bob", port.call("POST", "bob", "key-of-bob"));
        }
    }

    @Test
    void nobodyElseChangesAnything() throws IOException {
        try (Port port = new Port(entry("alice", "key-of-alice") + "," + entry("bob", "key-of-bob"))) {
            assertEquals("401", port.call("POST", null, null));
            assertEquals("401", port.call("DELETE", null, null));
            assertEquals("401", port.call("POST", "alice", "key-of-bob"));
            assertEquals("401", port.call("POST", "carol", "key-of-alice"));
            assertEquals("401", port.call("POST", "alice", ""));
            // What the settings hold opens nothing.
            assertEquals("401", port.call("POST", "alice", entry("alice", "key-of-alice").substring(6)));
        }
        try (Port port = new Port("")) {
            assertEquals("401", port.call("POST", "alice", "key-of-alice"));
        }
    }

    @Test
    void readingNeedsNoKey() throws IOException {
        try (Port port = new Port(entry("alice", "key-of-alice"))) {
            assertEquals("200 null", port.call("GET", null, null));
            assertEquals("200", port.call("HEAD", null, null));
        }
    }

    @Test
    void aCallerWithoutAKeyIsRefusedBeforeItsBodyHasCome() throws IOException {
        try (Port port = new Port(entry("alice", "key-of-alice"))) {
            assertEquals("401", port.call("POST", null, null, "Content-Length: 1000000\r\n"));
        }
    }

    @Test
    void theLogSaysWhoseKeyWasRefused() throws IOException {
        try (Port port = new Port(entry("alice", "key-of-alice"))) {
            Logger logger = (Logger) LoggerFactory.getLogger(ManagementOperators.class);
            ListAppender<ILoggingEvent> log = new ListAppender<>();
            log.start();
            logger.addAppender(log);
            try {
                assertEquals("200 alice", port.call("POST", "alice", "key-of-alice"));
                assertEquals("401", port.call("POST", null, null));
                assertEquals("401", port.call("POST", "alice", "another"));
                // Somebody may type the key where the name goes.
                assertEquals("401", port.call("POST", "key-of-alice", "alice"));
            } finally {
                logger.detachAppender(log);
            }
            assertEquals(List.of("WARN event=management.key_refused operator=alice",
                    "WARN event=management.key_refused operator=(none of this host's)"),
                log.list.stream().map(line -> line.getLevel() + " " + line.getFormattedMessage()).toList());
        }
    }

    @Test
    void aPortThatWouldTakeTheWrongOnesDoesNotStart() {
        String hash = entry("alice", "key-of-alice").substring(6);
        // The last but one is a key as the guide has it made, where its SHA-256 belongs.
        for (String wrong : List.of("alice", "alice:key-of-alice", "alice:" + hash.substring(1), ":" + hash,
                "ali ce:" + hash, "alice:t3sWpZ0gk1Yd0h6xKqQ0iTnq9m1c3m4oV2yJb8Zt5rE=", " ")) {
            Throwable refused = root(assertThrows(RuntimeException.class, () -> new Port(entry("bob", "b") + "," + wrong)));
            assertTrue(refused.getMessage().startsWith("Entry 2 of brix.runtime-shell.operators "), refused.getMessage());
            assertFalse(refused.getMessage().contains("key-of-alice"), refused.getMessage());
        }
        Throwable twice = root(assertThrows(RuntimeException.class,
            () -> new Port(entry("alice", "key-of-alice") + "," + entry("alice", "another"))));
        assertEquals("brix.runtime-shell.operators names the operator 'alice' twice", twice.getMessage());
        Throwable shared = root(assertThrows(RuntimeException.class,
            () -> new Port("alice:" + hash + "," + entry("bob", "b") + ",carol:" + hash.toUpperCase(Locale.ROOT))));
        assertEquals("Entries 1 and 3 of brix.runtime-shell.operators have the same key: the audit could not tell the two "
            + "operators apart", shared.getMessage());
    }

    /** What the settings hold of an operator: {@code printf %s "$key" | sha256sum}. */
    private static String entry(String name, String key) {
        try {
            return name + ":" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Throwable root(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TomcatServletWebServerAutoConfiguration.class)
    static class WhoCalls {

        @Bean
        ManagementOperators operators(Environment environment) {
            return new ManagementOperators(Binder.get(environment).bindOrCreate("brix.runtime-shell",
                RuntimeShellBootstrapProperties.class).operatorKeys());
        }

        @Bean
        ServletRegistrationBean<HttpServlet> who() {
            return new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    byte[] name = String.valueOf(request.getRemoteUser()).getBytes(StandardCharsets.UTF_8);
                    response.setContentLength(name.length);
                    response.getOutputStream().write(name);
                }
            }, "/*");
        }
    }

    /** A port that names its operators. */
    private static final class Port implements AutoCloseable {

        private final ConfigurableApplicationContext context;

        Port(String operators) {
            SpringApplication application = new SpringApplication(WhoCalls.class);
            application.setRegisterShutdownHook(false);
            context = application.run("--server.port=0", "--server.shutdown=immediate",
                "--brix.runtime-shell.operators=" + operators);
        }

        String call(String method, String name, String key) throws IOException {
            return call(method, name, key, "Content-Length: 0\r\n");
        }

        /** The status of the answer, and its body when the status is 200. */
        String call(String method, String name, String key, String lines) throws IOException {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            String authorization = name == null ? "" : "Authorization: Basic " + Base64.getEncoder()
                .encodeToString((name + ":" + key).getBytes(StandardCharsets.UTF_8)) + "\r\n";
            try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), port)) {
                caller.setSoTimeout(10_000);
                caller.getOutputStream().write((method + " /actuator/events/a HTTP/1.1\r\nHost: host\r\n" + authorization
                    + lines + "\r\n").getBytes(StandardCharsets.US_ASCII));
                BufferedReader answer = new BufferedReader(new InputStreamReader(caller.getInputStream(),
                    StandardCharsets.UTF_8));
                String status = answer.readLine().split(" ")[1];
                int length = 0;
                for (String head = answer.readLine(); head != null && !head.isEmpty(); head = answer.readLine()) {
                    if (head.startsWith("Content-Length: ")) {
                        length = Integer.parseInt(head.substring(16));
                    }
                }
                char[] body = new char["200".equals(status) && !"HEAD".equals(method) ? length : 0];
                for (int read = 0; read < body.length;) {
                    read += answer.read(body, read, body.length - read);
                }
                return (status + " " + new String(body)).trim();
            }
        }

        @Override
        public void close() {
            context.close();
        }
    }
}
