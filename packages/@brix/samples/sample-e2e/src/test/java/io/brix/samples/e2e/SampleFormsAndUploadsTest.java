/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.samples.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.servlet.autoconfigure.MultipartAutoConfiguration;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.runtime.orchestrator.bootstrap.RequestBodyAutoConfiguration;
import tools.jackson.databind.ObjectMapper;

/**
 * A host reads no form and no upload before it knows who sent it (root BRX-RS-MANIFEST-022; standard-link plan §11.1,
 * item 4 of the 22, D400). Each host here is a real Tomcat that Spring Boot has set up, with a filter that asks for a
 * parameter as the one in front of the sign-in pages does. The callers send the head of a request and never the body it
 * announces: a host that reads the body first does not answer them.
 */
class SampleFormsAndUploadsTest {

    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String UPLOAD = "multipart/form-data; boundary=part";

    @Test
    void aCallerIsRefusedBeforeItsFormOrUploadHasCome() throws IOException {
        try (Host host = new Host()) {
            for (String method : new String[] {"PUT", "PATCH", "DELETE"}) {
                assertEquals("401", host.call(method + " /refusing", FORM, 100, ""), method + " form");
            }
            for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE", "GET"}) {
                assertEquals("401", host.call(method + " /refusing", UPLOAD, 100, ""), method + " upload");
            }
        }
    }

    @Test
    void aHostWhoseOwnControllersTakeThemSaysSo() throws IOException {
        String upload = "--part\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f\"\r\n\r\nabc\r\n"
            + "--part--\r\n";
        try (Host host = new Host("spring.servlet.multipart.enabled=true", "spring.mvc.formcontent.filter.enabled=true",
                "test.asks=false")) {
            assertEquals("200 3", host.call("POST /taking", UPLOAD, upload.length(), upload));
            assertEquals("200 b", host.call("PUT /form", FORM, 3, "a=b"));
            // Its other controllers still answer without a look at what they are sent.
            assertEquals("401", host.call("POST /refusing", UPLOAD, 100, ""));
        }
    }

    @Test
    void theHostsMapperKeepsNoNameThatACallerSent() {
        // Point 4c of the 22: from the table of the names it has read, Jackson would give the same String again.
        try (Host host = new Host()) {
            ObjectMapper json = host.context.getBean(ObjectMapper.class);
            assertNotSame(nameIn(json), nameIn(json));
        }
    }

    private static String nameIn(ObjectMapper json) {
        return json.readTree("{\"named\":0}".getBytes(StandardCharsets.UTF_8)).propertyNames().iterator().next();
    }

    /** What stands in front of a host's own code, and that code. */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class, MultipartAutoConfiguration.class, JacksonAutoConfiguration.class,
        RequestBodyAutoConfiguration.class})
    @Import(Entries.class)
    static class Assembled {

        @Bean
        Filter asking(org.springframework.core.env.Environment settings) {
            boolean asks = settings.getProperty("test.asks", Boolean.class, true);
            return (request, response, chain) -> {
                // Tomcat parses a form sent with POST for it: that is the one a filter should not do this to.
                if (asks) {
                    request.getParameter("lang");
                }
                chain.doFilter(request, response);
            };
        }
    }

    @RestController
    static class Entries {

        @RequestMapping("/refusing")
        ResponseEntity<Void> refuse() {
            return ResponseEntity.status(401).build();
        }

        @RequestMapping("/taking")
        String take(@RequestParam("file") MultipartFile file) {
            return String.valueOf(file.getSize());
        }

        @RequestMapping("/form")
        String form(@RequestParam("a") String a) {
            return a;
        }
    }

    /** A host on a port of its own. */
    private static final class Host implements AutoCloseable {

        private final org.springframework.context.ConfigurableApplicationContext context;
        private final int port;

        Host(String... settings) {
            SpringApplication application = new SpringApplication(Assembled.class);
            String[] arguments = new String[settings.length + 2];
            arguments[0] = "--server.port=0";
            arguments[1] = "--server.shutdown=immediate";
            for (int i = 0; i < settings.length; i++) {
                arguments[i + 2] = "--" + settings[i];
            }
            context = application.run(arguments);
            port = ((WebServerApplicationContext) context).getWebServer().getPort();
        }

        /** The status and the body of the answer to a call, or "no answer" when none has come in five seconds. */
        String call(String line, String type, int length, String body) throws IOException {
            try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), port)) {
                caller.setSoTimeout(5_000);
                caller.getOutputStream().write((line + " HTTP/1.1\r\nHost: host\r\nContent-Type: " + type
                    + "\r\nContent-Length: " + length + "\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
                BufferedReader answer = new BufferedReader(
                    new InputStreamReader(caller.getInputStream(), StandardCharsets.US_ASCII));
                String status = answer.readLine().split(" ")[1];
                int announced = 0;
                for (String head = answer.readLine(); head != null && !head.isEmpty(); head = answer.readLine()) {
                    if (head.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                        announced = Integer.parseInt(head.substring(15).trim());
                    }
                }
                char[] text = new char[announced];
                for (int read = 0; read < announced;) {
                    read += answer.read(text, read, announced - read);
                }
                return (status + " " + new String(text)).trim();
            } catch (java.net.SocketTimeoutException none) {
                return "no answer";
            }
        }

        @Override
        public void close() {
            context.close();
        }
    }
}
