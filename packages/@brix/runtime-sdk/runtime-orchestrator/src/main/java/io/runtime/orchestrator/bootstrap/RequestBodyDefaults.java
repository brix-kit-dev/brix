/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.DefaultPropertiesPropertySource;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Has a host read no form and no upload before it knows who sent it, and no long form at all, unless the host's own
 * settings say otherwise (root BRX-RS-MANIFEST-022; standard-link plan §11.1, item 4 of the 22, D400).
 *
 * <p>Spring Boot reads both for whoever calls: a filter in front of the access checks parses every form sent with
 * {@code PUT}, {@code PATCH} or {@code DELETE}, and the {@code DispatcherServlet} every multipart body before it looks
 * for a controller. With uploads off the servlet container parses none either when a filter asks for a parameter. The
 * endpoints take JSON only, so a host needs neither. One whose own controllers do sets
 * {@code spring.mvc.formcontent.filter.enabled} or {@code spring.servlet.multipart.enabled} to {@code true}; the parts
 * of an upload are then parsed when the controller asks for them, and not before, as long as no filter asks for a
 * parameter. The defaults are Spring Boot's own default properties, which anything the host says comes before; an
 * application that turns the runtime shell off gets none.</p>
 *
 * <p>A form sent with {@code POST} the servlet container reads itself, as the sign-in's protocol entries need it to:
 * 64 KB at most, where Spring Boot lets it be 2 MB.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestBodyDefaults implements EnvironmentPostProcessor {

    private static final Map<String, Object> DEFAULTS = Map.of(
        "spring.mvc.formcontent.filter.enabled", false,
        "spring.servlet.multipart.enabled", false,
        "spring.servlet.multipart.resolve-lazily", true,
        "server.tomcat.max-http-form-post-size", "64KB");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getProperty("brix.runtime-shell.enabled", Boolean.class, true)) {
            return;
        }
        Map<String, Object> unsaid = new HashMap<>(DEFAULTS);
        unsaid.keySet().removeIf(environment::containsProperty);
        DefaultPropertiesPropertySource.addOrMerge(unsaid, environment.getPropertySources());
    }
}
