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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.io.OutputStream;
import java.security.Principal;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;

import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.PluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.RequestBodyLimitFilter;
import io.runtime.orchestrator.endpoint.RuntimeShellEndpointController;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.DataScope;

class RuntimeShellBootstrapAutoConfigurationTest {

    @Test
    void webConfigurationWiresAuthCapabilityProviderIntoEndpointController() throws Exception {
        CapturingDispatcher dispatcher = new CapturingDispatcher();
        RuntimeShellEndpointController controller =
                new RuntimeShellBootstrapAutoConfiguration.RuntimeShellWebConfiguration()
                        .runtimeShellEndpointController(dispatcher, provider(new TestAuthCapability("1001")),
                            mapper());

        controller.dispatch(request());

        assertEquals(List.of("1001"), dispatcher.headers.get("x-actor-id"));
    }

    @Test
    void theHostLimitsEveryRequestsBodyBeforeAnyFilterReadsOne() throws Exception {
        // Standard-link plan §11.1, hardening item 6, D280: 1 MiB unless the host sets another limit.
        assertEquals(1024 * 1024, longestBody(new RuntimeShellBootstrapProperties()));
        RuntimeShellBootstrapProperties configured = new Binder(new MapConfigurationPropertySource(
            Map.of("brix.runtime-shell.max-request-body-size", "64KB")))
            .bind("brix.runtime-shell", RuntimeShellBootstrapProperties.class).get();
        assertEquals(64 * 1024, longestBody(configured));
        // An empty setting binds no value, as for the host's settings bean, so the host keeps the default.
        RuntimeShellBootstrapProperties empty = new RuntimeShellBootstrapProperties();
        new Binder(new MapConfigurationPropertySource(Map.of("brix.runtime-shell.max-request-body-size", "")))
            .bind("brix.runtime-shell", Bindable.ofInstance(empty));
        assertEquals(1024 * 1024, longestBody(empty));
        configured.setMaxRequestBodySize(DataSize.ofBytes(0));
        assertThrows(IllegalArgumentException.class, () -> longestBody(configured));

        FilterRegistrationBean<RequestBodyLimitFilter> registration = limit(new RuntimeShellBootstrapProperties());
        // Without patterns or servlets of its own a filter is mapped to every path.
        assertTrue(registration.getUrlPatterns().isEmpty() && registration.getServletNames().isEmpty()
            && registration.getServletRegistrationBeans().isEmpty());
        // Spring Boot's order of its filter for forms sent with PUT, PATCH or DELETE, which reads them whole.
        assertTrue(registration.getOrder() < -9900, "order " + registration.getOrder());
    }

    private static FilterRegistrationBean<RequestBodyLimitFilter> limit(RuntimeShellBootstrapProperties properties) {
        return new RuntimeShellBootstrapAutoConfiguration.RuntimeShellWebConfiguration()
            .runtimeShellRequestBodyLimit(properties);
    }

    /** How many bytes of an endless body the registered filter lets a reader have, without the one that is too many. */
    private static long longestBody(RuntimeShellBootstrapProperties properties) throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/api/identify") {
            @Override
            public ServletInputStream getInputStream() {
                return new DelegatingServletInputStream(new InputStream() {
                    @Override
                    public int read() {
                        read.incrementAndGet();
                        return 'a';
                    }
                });
            }
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        limit(properties).getFilter().doFilter(request, response,
            (limited, answer) -> limited.getInputStream().transferTo(OutputStream.nullOutputStream()));
        assertEquals(413, response.getStatus());
        return read.get() - 1;
    }

    private static HttpServletRequest request() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        when(request.getRequestURI()).thenReturn("/api/platform/admins");
        when(request.getContextPath()).thenReturn("");
        when(request.getParameterMap()).thenReturn(Map.of());
        when(request.getHeaderNames()).thenReturn(Collections.emptyEnumeration());
        return request;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<tools.jackson.databind.ObjectMapper> mapper() {
        ObjectProvider<tools.jackson.databind.ObjectMapper> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(org.mockito.ArgumentMatchers.any()))
            .thenReturn(tools.jackson.databind.json.JsonMapper.builder().build());
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<AuthCapability> provider(AuthCapability authCapability) {
        ObjectProvider<AuthCapability> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(authCapability);
        return provider;
    }

    private static final class CapturingDispatcher implements PluginEndpointDispatcher {

        private Map<String, List<String>> headers = Map.of();

        @Override
        public void replaceSnapshot(Collection<EndpointRoute> routes) {
        }

        @Override
        public Object invoke(
                String method,
                String path,
                Object body,
                Map<String, List<String>> queryParameters,
                Map<String, List<String>> headers) {
            this.headers = headers;
            return Map.of(
                    "ok", true,
                    "at", Instant.EPOCH.toString());
        }

        @Override
        public List<EndpointRoute> routes() {
            return List.of();
        }
    }

    private record TestAuthCapability(String actorId) implements AuthCapability {

        @Override
        public Principal getCurrentPrincipal() {
            return () -> actorId;
        }

        @Override
        public boolean hasPermission(String permission) {
            return false;
        }

        @Override
        public boolean hasRole(String role) {
            return false;
        }

        @Override
        public Set<DataScope> getAuthorizedScopes() {
            return Set.of();
        }
    }
}
