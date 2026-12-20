/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.starter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * What the starter puts into a host, its configurations and settings included. Whoever adds a bean or takes one out
 * changes this list: until point 45d-3 of the convergence list (standard-link plan §11.1) a component scan added a
 * client that sent the host's routes and plugins to a service outside, and the setting that turned the client off took
 * the host's error answers away with it.
 */
class StarterBeansTest {

    private static final String STARTER = "io.brix.platform.starter.";

    @EnableAutoConfiguration
    private static final class Host {
    }

    @Test
    void aWebHostGetsTheseBeansAndNoOthers() {
        new WebApplicationContextRunner().withUserConfiguration(Host.class).run(host ->
                assertThat(beansOfTheStarter(host.getBeanFactory())).containsExactly(
                        "audit.AuditAspect",
                        "audit.AuditableAspect",
                        "autoconfigure.CorsAutoConfiguration",
                        "autoconfigure.CorsAutoConfiguration.corsFilter",
                        "autoconfigure.FlywayAutoConfiguration",
                        "autoconfigure.FlywayAutoConfiguration.flywayConflictChecker",
                        "autoconfigure.FlywayAutoConfiguration.pluginFlywayConfigurer",
                        "autoconfigure.I18nAutoConfiguration",
                        "autoconfigure.I18nAutoConfiguration.messageSource",
                        "autoconfigure.I18nProperties",
                        "autoconfigure.JacksonAutoConfig",
                        "autoconfigure.JacksonAutoConfig.brixJsonMapperBuilderCustomizer",
                        "autoconfigure.OpenApiAutoConfiguration",
                        "autoconfigure.OpenApiAutoConfiguration.brixOpenAPI",
                        "autoconfigure.OpenApiAutoConfiguration.managementApiGroup",
                        "autoconfigure.OpenApiAutoConfiguration.publicApiGroup",
                        "autoconfigure.OpenApiProperties",
                        "autoconfigure.PlatformCacheAutoConfiguration",
                        "autoconfigure.PlatformCoreAutoConfiguration",
                        "autoconfigure.WebControllerAutoConfiguration",
                        "autoconfigure.WebMvcAutoConfiguration",
                        "autoconfigure.WebMvcAutoConfiguration.apiKeyAuthInterceptor",
                        "autoconfigure.WebMvcAutoConfiguration.platformClientInterceptors",
                        "autoconfigure.WebMvcAutoConfiguration.platformHeadersInterceptor",
                        "autoconfigure.WebMvcAutoConfiguration.tenantHeaderFilter",
                        "autoconfigure.WebMvcAutoConfiguration.traceHeaderInterceptor",
                        "cache.PlatformCacheProperties",
                        "config.CorsProperties",
                        "config.FlywayExtProperties",
                        "config.ServiceProperties",
                        "resilience.CircuitProtectedAspect",
                        "resilience.ResilienceProperties",
                        "web.GlobalExceptionHandler"));
    }

    /** Each bean by its class, or by the configuration and the method that make it, without the starter's package. */
    private static List<String> beansOfTheStarter(ConfigurableListableBeanFactory beans) {
        return Arrays.stream(beans.getBeanDefinitionNames()).map(name -> {
            String maker = beans.getBeanDefinition(name).getFactoryBeanName();
            return maker == null ? type(beans, name) : type(beans, maker) + "." + name;
        }).filter(bean -> bean.startsWith(STARTER) && !bean.startsWith(StarterBeansTest.class.getName()))
                .map(bean -> bean.substring(STARTER.length())).sorted().toList();
    }

    private static String type(ConfigurableListableBeanFactory beans, String name) {
        return beans.getType(name).getName().replaceFirst("\\$\\$.*", "");
    }
}
