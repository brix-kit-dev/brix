/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.Ordered;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.EndpointPolicies;
import io.runtime.orchestrator.endpoint.EndpointRequestBody;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.PluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.endpoint.RequestAdmissionFilter;
import io.runtime.orchestrator.endpoint.RequestBodyLimitFilter;
import io.runtime.orchestrator.endpoint.RuntimeShellEndpointController;
import io.runtime.orchestrator.external.ExternalHttpPolicies;
import io.runtime.orchestrator.external.ExternalHttpRuntime;
import io.runtime.orchestrator.external.ExternalHttpTransport;
import io.runtime.orchestrator.external.ExternalServiceDeclaration;
import io.runtime.orchestrator.invocation.MicrometerCallMetrics;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.ServiceLoadedTestPlugin;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.BrixExternalHttpException;
import io.runtime.sdk.capability.ExternalHttpCapability;
import io.runtime.sdk.capability.ExternalHttpRequest;
import io.runtime.sdk.capability.ExternalHttpResponse;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.registry.CapabilityRegistry;
import tools.jackson.databind.json.JsonMapper;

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
    void aHostWithoutAMapperReadsAsCarefullyAsOneWithSpringBoots() throws Exception {
        // Point 4c of the 22: it keeps no name that a caller sent, and takes no text in another charset for UTF-8.
        tools.jackson.databind.ObjectMapper own = RuntimeShellBootstrapAutoConfiguration.mapper(
            new StaticListableBeanFactory().getBeanProvider(tools.jackson.databind.ObjectMapper.class));
        byte[] named = "{\"named\":0}".getBytes(StandardCharsets.UTF_8);
        assertNotSame(own.readTree(named).propertyNames().iterator().next(),
            own.readTree(named).propertyNames().iterator().next());
        byte[] gbk = "\"张三\"".getBytes("GBK");
        assertThrows(tools.jackson.core.JacksonException.class, () -> own.readTree(gbk));
    }

    @Test
    void springPutsNoneOfTheHostsBeansIntoAPlugin() {
        // Root BRX-RS-MANIFEST-016 and MANIFEST-019: a plugin gets what its manifest names, from its context.
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            host.registerBean(CapabilityRegistry.class, () -> new DefaultCapabilityRegistry());
            host.registerBean(RuntimeShellFatalAction.class, () -> failure -> { });
            host.register(RuntimeShellBootstrapAutoConfiguration.class);
            host.refresh();

            assertEquals(List.of("service-loaded-test"), host.getBean(PluginRuntimeManager.class).prepare().stream()
                .map(plugin -> plugin.identity().pluginId()).toList());
        }
        assertNull(ServiceLoadedTestPlugin.fromSpring());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 256})
    void aHostWhoseEndWouldLookLikeAGoodOneDoesNotStart(int exitCode) {
        // The operating system keeps the last 8 bits of an exit code, so 256 reads as 0.
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            host.setEnvironment(new MockEnvironment().withProperty("brix.runtime-shell.fatal-exit-code",
                String.valueOf(exitCode)));
            host.registerBean(CapabilityRegistry.class, () -> new DefaultCapabilityRegistry());
            host.registerBean(RuntimeShellFatalAction.class, () -> failure -> { });
            host.register(RuntimeShellBootstrapAutoConfiguration.class);

            assertEquals("brix.runtime-shell.fatal-exit-code must be from 1 to 255", NestedExceptionUtils
                .getMostSpecificCause(assertThrows(BeanCreationException.class, host::refresh)).getMessage());
        }
    }

    @Test
    void aHostWithoutARelayStartsAndHasNoMessagesToShow() {
        // Root BRX-RS-HOST-025: where the messages are kept is looked up when an operator looks, so nothing has to be there.
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            host.registerBean(CapabilityRegistry.class, () -> new DefaultCapabilityRegistry());
            host.registerBean(RuntimeShellFatalAction.class, () -> failure -> { });
            host.register(RuntimeShellBootstrapAutoConfiguration.class);
            host.refresh();

            RuntimeMessageView.Overview overview =
                host.getBean(HostRuntimeOperationalView.class).messages().overview(RuntimeMessageView.Search.LATEST);

            assertEquals(List.of(), overview.messages());
            assertEquals(0, overview.backlog().waiting());
        }
    }

    @Test
    void noCallToAnExternalServiceLeavesTheHostInsideAUnitOfWork() {
        // Item 22 of the 22, D418, root BRX-RS-DATA-048: the host's persistence says whether one is open.
        AtomicBoolean open = new AtomicBoolean(true);
        AtomicInteger sent = new AtomicInteger();
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            host.setEnvironment(new MockEnvironment()
                .withProperty("brix.external-services.rates.base-url", "https://203.0.113.10"));
            host.registerBean(CapabilityRegistry.class, () -> new DefaultCapabilityRegistry());
            host.registerBean(RuntimeShellFatalAction.class, () -> failure -> { });
            host.registerBean(OwnerPersistenceProvider.class, () -> new UnitsOfWork(open));
            host.registerBean(ExternalHttpTransport.class, () -> (method, target, headers, body, timeout, longest) -> {
                sent.incrementAndGet();
                return new ExternalHttpResponse(200, Map.of(), new byte[0]);
            });
            host.register(RuntimeShellBootstrapAutoConfiguration.class);
            host.refresh();
            ExternalHttpRuntime external = host.getBean(ExternalHttpRuntime.class);
            external.register("plugin-a", List.of(new ExternalServiceDeclaration("rates", "rates",
                ExternalHttpPolicies.AUTH_NONE, ExternalHttpPolicies.TIMEOUT_DEFAULT, ExternalHttpPolicies.RETRY_NONE,
                ExternalHttpPolicies.CONCURRENCY_STANDARD)));
            ExternalHttpCapability.ExternalService rates = external.forModule("plugin-a").service("rates");

            BrixExternalHttpException refused = assertThrows(BrixExternalHttpException.class,
                () -> rates.send(ExternalHttpRequest.get("/today")));
            assertEquals("external_http.in_unit_of_work", refused.code().wireCode());
            assertEquals(0, sent.get());

            open.set(false);
            assertEquals(200, rates.send(ExternalHttpRequest.get("/today")).status());
        }
    }

    private record UnitsOfWork(AtomicBoolean open) implements OwnerPersistenceProvider {
        @Override
        public Optional<PersistenceCapability> forOwner(String ownerModuleId) {
            return Optional.empty();
        }

        public boolean inUnitOfWork() {
            return open.get();
        }
    }

    @Test
    void aHostWhoseOperatorsCannotBeRightDoesNotStart() {
        // It has no port of its own to manage it here: a wrong entry is found before any port of a host takes a call.
        try (AnnotationConfigApplicationContext host = new AnnotationConfigApplicationContext()) {
            host.setEnvironment(new MockEnvironment().withProperty("brix.runtime-shell.operators", "alice:the-key"));
            host.registerBean(CapabilityRegistry.class, () -> new DefaultCapabilityRegistry());
            host.registerBean(RuntimeShellFatalAction.class, () -> failure -> { });
            host.register(RuntimeShellBootstrapAutoConfiguration.class);

            BeanCreationException refused = assertThrows(BeanCreationException.class, host::refresh);

            assertTrue(NestedExceptionUtils.getMostSpecificCause(refused).getMessage()
                .startsWith("Entry 1 of brix.runtime-shell.operators "), refused.getMessage());
            assertFalse(refused.toString().contains("the-key"), refused.toString());
        }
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

    @Test
    void theHostWaitsForABodyThirtySecondsInAllUnlessItSetsAnotherTime() throws Exception {
        // Standard-link plan §11.1, point 2a, D281.
        assertEquals(Duration.ofSeconds(30), new RuntimeShellBootstrapProperties().getRequestBodyTimeout());
        RuntimeShellBootstrapProperties configured = new Binder(new MapConfigurationPropertySource(
            Map.of("brix.runtime-shell.request-body-timeout", "5s")))
            .bind("brix.runtime-shell", RuntimeShellBootstrapProperties.class).get();
        assertEquals(Duration.ofSeconds(5), configured.getRequestBodyTimeout());
        RuntimeShellBootstrapProperties empty = new RuntimeShellBootstrapProperties();
        new Binder(new MapConfigurationPropertySource(Map.of("brix.runtime-shell.request-body-timeout", "")))
            .bind("brix.runtime-shell", Bindable.ofInstance(empty));
        assertEquals(Duration.ofSeconds(30), empty.getRequestBodyTimeout());
        configured.setRequestBodyTimeout(Duration.ZERO);
        assertThrows(IllegalArgumentException.class, () -> limit(configured));
    }

    @Test
    void anAdministratorsPasskeyCountsForFiveMinutesUnlessTheHostSetsAnotherTime() {
        // Root BRX-RS-SECURITY-015, identity-auth §12: the length comes from the host's security profile.
        assertEquals(Duration.ofMinutes(5), stepUp(Map.of()));
        assertEquals(Duration.ofMinutes(5), stepUp(Map.of("brix.runtime-shell.endpoints.platform-step-up", "")));
        assertEquals(Duration.ofMinutes(2), stepUp(Map.of("brix.runtime-shell.endpoints.platform-step-up", "2m")));
        // Spring reads a number alone as milliseconds: 300 would refuse everybody, a second after they confirmed.
        for (String tooShort : List.of("300", "0s", "-5m", "59s")) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> stepUp(Map.of("brix.runtime-shell.endpoints.platform-step-up", tooShort)), tooShort);
            assertTrue(refused.getMessage().contains("platformStepUp must be at least PT1M"), refused.getMessage());
        }
    }

    @Test
    void whatTheStaffOfATenantHaveConfirmedCountsForAQuarterOfAnHourUnlessTheHostSetsAnotherTime() {
        String setting = "brix.runtime-shell.endpoints.staff-step-up";
        assertEquals(Duration.ofMinutes(15), limits(Map.of()).staffStepUp());
        assertEquals(Duration.ofMinutes(15), limits(Map.of(setting, "")).staffStepUp());
        assertEquals(Duration.ofMinutes(30), limits(Map.of(setting, "30m")).staffStepUp());
        // Each has a time of its own.
        assertEquals(Duration.ofMinutes(5), limits(Map.of(setting, "30m")).platformStepUp());
        IllegalArgumentException refused =
            assertThrows(IllegalArgumentException.class, () -> limits(Map.of(setting, "900")));
        assertTrue(refused.getMessage().contains("staffStepUp must be at least PT1M"), refused.getMessage());
    }

    private static Duration stepUp(Map<String, String> settings) {
        return limits(settings).platformStepUp();
    }

    private static EndpointPolicies.Limits limits(Map<String, String> settings) {
        RuntimeShellBootstrapProperties properties = new RuntimeShellBootstrapProperties();
        new Binder(new MapConfigurationPropertySource(settings))
            .bind("brix.runtime-shell", Bindable.ofInstance(properties));
        return properties.endpointLimits();
    }

    @Test
    void theHostDropsAsMuchOfAnUnreadBodyAsTheServletContainerWould() throws Exception {
        // Spring Boot's server.tomcat.max-swallow-size, 2 MiB unless set; a negative size drops all of it.
        assertEquals(2 * 1024 * 1024, dropped(new MockEnvironment(), 3 * 1024 * 1024));
        assertEquals(64 * 1024, dropped(new MockEnvironment().withProperty("server.tomcat.max-swallow-size", "64KB"),
            3 * 1024 * 1024));
        assertEquals(3 * 1024 * 1024, dropped(new MockEnvironment().withProperty("server.tomcat.max-swallow-size",
            "-1"), 3 * 1024 * 1024));
    }

    @Test
    void tomcatDropsNothingItselfAndWaitsForTheNextBytesOfABodyNoLongerThanTheHost() {
        // Standard-link plan §11.1, point 2a, D281.
        TomcatBodyWaits waits = new RuntimeShellBootstrapAutoConfiguration.RuntimeShellTomcatConfiguration()
            .runtimeShellTomcatBodyWaits(new RuntimeShellBootstrapProperties());
        for (int[] timeouts : new int[][] {{60_000, 30_000}, {10_000, 10_000}, {-1, 30_000}, {0, 30_000}}) {
            Connector connector = new Connector("HTTP/1.1");
            AbstractHttp11Protocol<?> http = (AbstractHttp11Protocol<?>) connector.getProtocolHandler();
            http.setConnectionTimeout(timeouts[0]);
            http.setMaxSwallowSize(2 * 1024 * 1024);
            http.setDisableUploadTimeout(true);

            waits.customize(connector);

            assertEquals(0, http.getMaxSwallowSize());
            // A read of a body sent in chunks waits for 15 bytes at most: no chunk extensions, no trailer fields.
            assertEquals(0, http.getMaxExtensionSize());
            assertEquals(2, http.getMaxTrailerSize());
            assertEquals(timeouts[1], http.getConnectionUploadTimeout(), "connection timeout " + timeouts[0]);
            assertFalse(http.getDisableUploadTimeout());
            // Its wait for a new request stays as it is.
            assertEquals(timeouts[0], http.getConnectionTimeout());
        }
        RuntimeShellBootstrapProperties shortest = new RuntimeShellBootstrapProperties();
        shortest.setRequestBodyTimeout(Duration.ofMillis(1));
        Connector connector = new Connector("HTTP/1.1");
        new TomcatBodyWaits(shortest.getRequestBodyTimeout()).customize(connector);
        assertEquals(1, ((AbstractHttp11Protocol<?>) connector.getProtocolHandler()).getConnectionUploadTimeout());
        // A time too long to count in milliseconds leaves the connection timeout, or the longest wait Tomcat takes.
        for (int[] timeouts : new int[][] {{60_000, 60_000}, {-1, Integer.MAX_VALUE}}) {
            Connector endless = new Connector("HTTP/1.1");
            AbstractHttp11Protocol<?> http = (AbstractHttp11Protocol<?>) endless.getProtocolHandler();
            http.setConnectionTimeout(timeouts[0]);
            new TomcatBodyWaits(Duration.ofSeconds(Long.MAX_VALUE)).customize(endless);
            assertEquals(timeouts[1], http.getConnectionUploadTimeout(), "connection timeout " + timeouts[0]);
        }

        // It sets up every connector of the host's Tomcat, after Spring Boot's own settings of server.tomcat, and
        // counts the waits of Tomcat's own reads of a body too, for every request to the host (point 2b, D282).
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory();
        waits.customize(factory);
        assertEquals(1, factory.getConnectorCustomizers().size());
        assertEquals(1, factory.getEngineValves().size());
        assertTrue(factory.getEngineValves().iterator().next() instanceof TomcatBodyWaitValve);
        assertEquals(Ordered.LOWEST_PRECEDENCE, waits.getOrder());
    }

    @Test
    void whatARequestToAnEndpointReadsBeforeItIsBounded() throws Exception {
        // Waits and connections design §3.1, D387. What is below /api alone is an endpoint. The filter that makes the
        // token of a console's session has the order -110, the one that checks a token -100, and both read.
        FilterRegistrationBean<RequestAdmissionFilter> registration =
            new RuntimeShellBootstrapAutoConfiguration.RuntimeShellWebConfiguration().runtimeShellRequestAdmission();
        assertEquals(List.of("/api/*"), List.copyOf(registration.getUrlPatterns()));
        assertEquals(-111, registration.getOrder());

        AtomicReference<Duration> left = new AtomicReference<>();
        registration.getFilter().doFilter(new MockHttpServletRequest("GET", "/api/orders"), new MockHttpServletResponse(),
            (request, response) -> left.set(RunningCall.admitted(() -> RunningCall.timeFor(Duration.ofHours(1)))));

        assertTrue(left.get().compareTo(RunningCall.ADMISSION) <= 0, "the check had " + left.get());
        assertEquals(Duration.ofHours(1), RunningCall.admitted(() -> RunningCall.timeFor(Duration.ofHours(1))),
            "what the thread does after the request has no such bound");
    }

    @Test
    void theHostCountsTheThreadsThatDoNotComeBack() {
        // Waits and connections design §3.8.
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObjectProvider<MeterRegistry> provider = new ObjectProvider<>() {
            @Override
            public Stream<MeterRegistry> stream() {
                return Stream.of(registry);
            }
        };
        try (MicrometerCallMetrics metrics =
                new RuntimeShellBootstrapAutoConfiguration.CallMeters().callMetrics(provider)) {
            metrics.takenBack("sample-orders", "http", "sample-orders.place.v1");
            metrics.stuck("sample-orders", "http", "sample-orders.place.v1", 1);
            System.gc();

            assertEquals(1.0, registry.get(MicrometerCallMetrics.TAKEN_BACK).tag("module", "sample-orders")
                .tag("kind", "http").tag("entry", "sample-orders.place.v1").counter().count());
            assertEquals(1.0, registry.get(MicrometerCallMetrics.STUCK).gauge().value());
            metrics.stuck("sample-orders", "http", "sample-orders.place.v1", -1);
            assertEquals(0.0, registry.get(MicrometerCallMetrics.STUCK).gauge().value());
        }
    }

    private static FilterRegistrationBean<RequestBodyLimitFilter> limit(RuntimeShellBootstrapProperties properties) {
        return limit(properties, new MockEnvironment());
    }

    private static FilterRegistrationBean<RequestBodyLimitFilter> limit(RuntimeShellBootstrapProperties properties,
            MockEnvironment environment) {
        return new RuntimeShellBootstrapAutoConfiguration.RuntimeShellWebConfiguration()
            .runtimeShellRequestBodyLimit(properties, environment);
    }

    /** How many bytes of a body of the given length, announced and unread, the registered filter drops after a call. */
    private static long dropped(MockEnvironment environment, long length) throws Exception {
        AtomicLong read = new AtomicLong();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/api/identify") {
            @Override
            public long getContentLengthLong() {
                return length;
            }

            @Override
            public ServletInputStream getInputStream() {
                return new DelegatingServletInputStream(new InputStream() {
                    @Override
                    public int read() {
                        if (read.get() == length) {
                            return -1;
                        }
                        read.incrementAndGet();
                        return 'a';
                    }
                });
            }
        };
        MockHttpServletResponse response = new MockHttpServletResponse();
        limit(new RuntimeShellBootstrapProperties(), environment).getFilter().doFilter(request, response,
            (limited, answer) -> ((MockHttpServletResponse) answer).setStatus(401));
        assertEquals(401, response.getStatus());
        return read.get();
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
        when(request.getHeaderNames()).thenReturn(Collections.emptyEnumeration());
        return request;
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<tools.jackson.databind.ObjectMapper> mapper() {
        ObjectProvider<tools.jackson.databind.ObjectMapper> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable(org.mockito.ArgumentMatchers.any()))
            .thenReturn(JsonMapper.builder().build());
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
        public void replaceSnapshot(Collection<EndpointRoute> routes, TenantGrantTable grants) {
        }

        @Override
        public EndpointResponse invoke(
                String method,
                String path,
                EndpointRequestBody body,
                Map<String, List<String>> queryParameters,
                Map<String, List<String>> headers,
                Consumer<String> traceIds) {
            this.headers = headers;
            return new EndpointResponse(200, JsonMapper.builder().build().valueToTree(Map.of(
                    "ok", true,
                    "at", Instant.EPOCH.toString())));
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
    }
}
