/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.json.JsonFactoryBuilder;

/**
 * Bounds what a request's body costs a host that does not know yet who sent it, where no setting of Spring Boot's does
 * (standard-link plan §11.1, item 4 of the 22, D400); {@link RequestBodyDefaults} has the settings.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "brix.runtime-shell", name = "enabled", havingValue = "true", matchIfMissing = true)
public class RequestBodyAutoConfiguration {

    /**
     * Has a mapper make the names in a text anew each time it reads one (point 4c). Jackson would keep those it has
     * read, thousands of them and however long, in one table for the whole host, to save the work the next time; but
     * this mapper reads what anybody sends.
     *
     * @param json what the mapper is built on
     * @return the same
     */
    static JsonFactoryBuilder keepNoNames(JsonFactoryBuilder json) {
        return json.disable(TokenStreamFactory.Feature.CANONICALIZE_PROPERTY_NAMES).inputDecorator(new StrictUtf8());
    }

    /** The host's JSON, which Spring Boot sets up. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.jackson.autoconfigure.JsonFactoryBuilderCustomizer")
    static class HostJson {

        /**
         * Has the host's mapper keep no names (point 4c). A customizer of the host's own comes after this one.
         *
         * @return the customizer
         */
        @Bean
        @Order(Ordered.HIGHEST_PRECEDENCE)
        JsonFactoryBuilderCustomizer runtimeShellKeepsNoNames() {
            return RequestBodyAutoConfiguration::keepNoNames;
        }
    }

    /** The management endpoints that the host serves with Spring MVC, on whichever port. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {"org.springframework.boot.webmvc.actuate.endpoint.web.WebMvcEndpointHandlerMapping",
        "org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter"})
    static class ManagementEndpoints {

        /**
         * Has them take short bodies only (point 4d).
         *
         * @return the advice
         */
        @Bean
        ManagementEndpointBodies runtimeShellManagementEndpointBodies() {
            return new ManagementEndpointBodies();
        }
    }
}
