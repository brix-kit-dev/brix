/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.util.unit.DataSize;

import io.runtime.orchestrator.endpoint.RequestBodyLimitFilter;

/**
 * Sets up a management port of the host's own (standard-link plan §11.1, item 3 of the 22, D399). Spring Boot gives it a
 * servlet container of its own, which has nothing of what the runtime puts in front of the host's port: here it gets the
 * operators' keys, and the same limits on what a request's body may be and how long it may take.
 *
 * <p>A host that serves its management endpoints on its main port gets none of it, and the endpoints for messages take
 * no change there: no operator is authenticated. Nor does a management port that is not Tomcat's.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
@ManagementContextConfiguration(value = ManagementContextType.CHILD, proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(name = {"org.apache.catalina.authenticator.BasicAuthenticator",
    "org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory"})
@EnableConfigurationProperties(RuntimeShellBootstrapProperties.class)
public class ManagementPortConfiguration {

    /**
     * How long a body the port takes. An operation takes a few words, and one that only reads takes none; but Spring
     * Boot reads the JSON body of those too, for whoever calls.
     */
    private static final DataSize LONGEST_BODY = DataSize.ofKilobytes(16);

    /**
     * Has the port take changes from the host's operators only.
     *
     * @param properties the host's settings
     * @return the customizer
     */
    @Bean
    ManagementOperators managementOperators(RuntimeShellBootstrapProperties properties) {
        return new ManagementOperators(properties.operatorKeys());
    }

    /**
     * Has the port wait for a body no longer than the host's port does.
     *
     * @param properties the host's settings
     * @return the customizer
     */
    @Bean
    TomcatBodyWaits managementBodyWaits(RuntimeShellBootstrapProperties properties) {
        return new TomcatBodyWaits(properties.getRequestBodyTimeout());
    }

    /**
     * Has the port take short bodies only.
     *
     * @param properties the host's settings
     * @param environment the host's environment
     * @return the filter, for every path
     */
    @Bean
    FilterRegistrationBean<RequestBodyLimitFilter> managementRequestBodyLimit(
            RuntimeShellBootstrapProperties properties, Environment environment) {
        return RuntimeShellBootstrapAutoConfiguration.requestBodyLimit(LONGEST_BODY, properties, environment);
    }
}
