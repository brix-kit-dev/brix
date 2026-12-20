/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.server.servlet.context.AnnotationConfigServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;

/**
 * Nothing that the starter puts in front of a host's entries reads a request's body: the access checks come first (root
 * BRX-RS-MANIFEST-022). Until point 45i of the convergence list (standard-link plan §11.1) a filter looked for the
 * tenant among the parameters, and to find them the container read the form of every caller, signed in or not.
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
    }

    @ParameterizedTest
    @ValueSource(strings = {"application/x-www-form-urlencoded", "multipart/form-data; boundary=part"})
    void aCallerIsRefusedBeforeItsFormHasCome(String form) {
        new WebApplicationContextRunner(AnnotationConfigServletWebServerApplicationContext::new)
                .withPropertyValues("server.port=0", "server.shutdown=immediate")
                .withUserConfiguration(Host.class)
                .run(host -> {
                    int port = host.getSourceApplicationContext(AnnotationConfigServletWebServerApplicationContext.class)
                            .getWebServer().getPort();
                    try (Socket caller = new Socket(InetAddress.getLoopbackAddress(), port)) {
                        caller.setSoTimeout(10_000);
                        caller.getOutputStream().write(("POST /entry HTTP/1.1\r\nHost: host\r\nContent-Type: " + form
                                + "\r\nContent-Length: 100\r\n\r\n").getBytes(StandardCharsets.US_ASCII));

                        String answer = new BufferedReader(
                                new InputStreamReader(caller.getInputStream(), StandardCharsets.US_ASCII)).readLine();

                        assertThat(answer).startsWith("HTTP/1.1 401");
                    }
                });
    }
}
