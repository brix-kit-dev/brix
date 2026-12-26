/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * What a host says of Spring Boot's settings for forms and uploads comes before what the runtime says (standard-link
 * plan §11.1, item 4 of the 22, D400). What the settings do is in sample-e2e's {@code SampleFormsAndUploadsTest}.
 */
class RequestBodyDefaultsTest {

    @Test
    void aHostReadsNeitherFormsNorUploadsUnlessItSaysSo() {
        assertEquals("false false true 64KB", settings());
        assertEquals("true false true 1MB", settings("--spring.mvc.formcontent.filter.enabled=true",
            "--server.tomcat.max-http-form-post-size=1MB"));
        assertEquals("false true false 64KB", settings("--spring.servlet.multipart.enabled=true",
            "--spring.servlet.multipart.resolve-lazily=false"));
    }

    @Test
    void whateverTheHostSaysComesFirstWhereverItSaysIt(@TempDir Path folder) throws Exception {
        Path file = Files.writeString(folder.resolve("host.yml"), "spring.servlet.multipart.enabled: true\n");
        assertEquals("false true true 64KB", settings("--spring.config.location=" + file.toUri()));

        SpringApplication application = new SpringApplication(RequestBodyDefaultsTest.class);
        application.setDefaultProperties(Map.of("spring.servlet.multipart.enabled", "true", "other", "kept"));
        assertEquals("false true true 64KB", settings(application));
    }

    @Test
    void anApplicationWithoutTheRuntimeShellIsLeftAlone() {
        assertEquals("null null null null", settings("--brix.runtime-shell.enabled=false"));
    }

    private static String settings(String... ofTheHost) {
        return settings(new SpringApplication(RequestBodyDefaultsTest.class), ofTheHost);
    }

    private static String settings(SpringApplication application, String... ofTheHost) {
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setRegisterShutdownHook(false);
        try (ConfigurableApplicationContext host = application.run(ofTheHost)) {
            return host.getEnvironment().getProperty("spring.mvc.formcontent.filter.enabled") + " "
                + host.getEnvironment().getProperty("spring.servlet.multipart.enabled") + " "
                + host.getEnvironment().getProperty("spring.servlet.multipart.resolve-lazily") + " "
                + host.getEnvironment().getProperty("server.tomcat.max-http-form-post-size");
        }
    }
}
