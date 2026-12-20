/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Nothing that the starter puts in front of a host's entries reads a request's body: the access checks come first (root
 * BRX-RS-MANIFEST-022). Until point 45i of the convergence list (standard-link plan §11.1) a filter looked for the
 * tenant among the parameters, and to find them the container read the form of every caller, signed in or not. The
 * container also answered a request it could not read there and then; now Spring is the first to find out.
 */
class RequestBodyTest {

    @EnableAutoConfiguration
    private static final class Host {

        /** An entry that refuses its callers without a look at what they send. */
        @Bean
        ServletRegistrationBean<HttpServlet> entry() {
            ServletRegistrationBean<HttpServlet> entry = new ServletRegistrationBean<>(new HttpServlet() {
                @Override
                protected void doPost(HttpServletRequest request, HttpServletResponse response) {
                    response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                }
            }, "/entry");
            entry.setMultipartConfig(new MultipartConfigElement(""));
            return entry;
        }

        @Bean
        Asking asking() {
            return new Asking();
        }
    }

    /** A controller that asks for a parameter itself, as those of the login pages do. */
    @RestController
    static class Asking {

        @RequestMapping("/asking")
        String ask(@RequestParam(name = "a", required = false) String a) {
            return "a=" + a;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/x-www-form-urlencoded", "multipart/form-data; boundary=part"})
    void aCallerIsRefusedBeforeItsFormHasCome(String form) {
        onAHost(port -> {
            try (Socket caller = call(port, "POST /entry", "Content-Type: " + form + "\r\nContent-Length: 100", "")) {
                String answer = new BufferedReader(
                        new InputStreamReader(caller.getInputStream(), StandardCharsets.US_ASCII)).readLine();

                assertThat(answer).startsWith("HTTP/1.1 401");
            }
        });
    }

    @Test
    void aRequestThatCannotBeReadIsNoFailureOfTheHosts() {
        onAHost(port -> {
            assertThat(answer(port, "GET /asking?a=b", "Accept: */*", "")).startsWith("HTTP/1.1 200").endsWith("a=b");
            assertThat(answer(port, "GET /asking?a=%zz", "Accept: */*", ""))
                    .startsWith("HTTP/1.1 400").contains("PLATFORM-V-001");
            assertThat(answer(port, "POST /asking", "Content-Type: multipart/form-data\r\nContent-Length: 1", "x"))
                    .startsWith("HTTP/1.1 400").contains("PLATFORM-V-001");
            assertThat(upload(port, "name=\"f\"; filename=\"f\"", "x".repeat(2048)))
                    .startsWith("HTTP/1.1 413").contains("PLATFORM-V-002");
            assertThat(upload(port, "name=\"f\"; filename", "x"))
                    .startsWith("HTTP/1.1 400").contains("PLATFORM-V-001");
        });
    }

    @Test
    void anUploadThatTheHostCannotKeepIsAFailureOfTheHosts(@TempDir Path directory) throws IOException {
        Path file = Files.createFile(directory.resolve("no-directory"));
        onAHost(port -> assertThat(upload(port, "name=\"f\"; filename=\"f\"", "x"))
                .startsWith("HTTP/1.1 500").contains("PLATFORM-S-001"), "spring.servlet.multipart.location=" + file);
    }

    /** What is done with a host that answers on the port. */
    private interface Calls {

        void make(int port) throws IOException;
    }

    /** Starts a host on a real Tomcat, which takes files of 1 KB. */
    private static void onAHost(Calls calls, String... settings) {
        new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                .withPropertyValues("server.port=0", "server.shutdown=immediate",
                        "spring.servlet.multipart.max-file-size=1KB")
                .withPropertyValues(settings)
                .withUserConfiguration(Host.class)
                .run(host -> calls.make(host
                        .getSourceApplicationContext(AnnotationConfigServletWebServerApplicationContext.class)
                        .getWebServer().getPort()));
    }

    /** The whole answer to a multipart body of one part with the head and the content. */
    private static String upload(int port, String head, String content) throws IOException {
        String body = "--part\r\nContent-Disposition: form-data; " + head + "\r\n\r\n" + content + "\r\n--part--\r\n";
        return answer(port, "POST /asking",
                "Content-Type: multipart/form-data; boundary=part\r\nContent-Length: " + body.length(), body);
    }

    /** The whole answer to a call, after which the host closes the connection. */
    private static String answer(int port, String line, String headers, String body) throws IOException {
        try (Socket caller = call(port, line, headers + "\r\nConnection: close", body)) {
            return new String(caller.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }

    private static Socket call(int port, String line, String headers, String body) throws IOException {
        Socket caller = new Socket(InetAddress.getLoopbackAddress(), port);
        caller.setSoTimeout(10_000);
        caller.getOutputStream().write((line + " HTTP/1.1\r\nHost: host\r\n" + headers + "\r\n\r\n" + body)
                .getBytes(StandardCharsets.US_ASCII));
        return caller;
    }
}
