/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.orchestrator.bootstrap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.GenericApplicationContext;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.invocation.Undeclared;
import io.runtime.orchestrator.plugin.PluginRuntimeManager;
import io.runtime.orchestrator.plugin.PluginRuntimeException;
import io.runtime.orchestrator.plugin.TestPluginRuntimes;

class RuntimeShellBootstrapTest {

    @Test
    void staticStartClosesApplicationContextWhenBootstrapFails() {
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            List::of,
            plugin -> Optional.empty(),
            new DefaultCapabilityRegistry(),
            List.of("required-plugin"));
        RuntimeShellBootstrap bootstrap = new RuntimeShellBootstrap(TestPluginRuntimes.host(manager));
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(RuntimeShellBootstrap.class, () -> bootstrap);
        context.refresh();

        assertThrows(PluginRuntimeException.class, () -> RuntimeShellBootstrap.start(context));
        assertFalse(context.isActive());
    }

    /** What keeps a host from starting, and what its one ERROR line says of it. */
    static Stream<Arguments> failures() {
        Throwable lacksAClass = new NoClassDefFoundError("io/acme/Gone");
        return Stream.of(
            arguments(lacksAClass, "java.lang.NoClassDefFoundError: io/acme/Gone"),
            arguments(new IOException("no such file"), "java.io.IOException: no such file"),
            arguments(new PluginRuntimeException("Failed to discover the plugins", new ServiceConfigurationError(
                    "Provider io.acme.OrdersPlugin could not be instantiated", lacksAClass)),
                PluginRuntimeException.class.getName() + ": Failed to discover the plugins; caused by "
                    + "java.util.ServiceConfigurationError: Provider io.acme.OrdersPlugin could not be instantiated; "
                    + "caused by java.lang.NoClassDefFoundError: io/acme/Gone"));
    }

    @ParameterizedTest
    @MethodSource("failures")
    void aHostThatDoesNotStartSaysWhyOnceAndEndsItsProcess(Throwable failure, String reason) {
        // Review of 2026-12-25, finding 9: with a class missing the process stayed alive, never ready, without an ERROR.
        List<String> ends = new ArrayList<>();
        GenericApplicationContext context = new GenericApplicationContext();
        hostThatFailsWith(failure, context, end ->
            ends.add(end.errorCode() + ", context active: " + context.isActive()));
        Logger logger = (Logger) LoggerFactory.getLogger(HostBootstrapCoordinator.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        try {
            assertSame(failure, assertThrows(Throwable.class, () -> RuntimeShellBootstrap.start(context)));
        } finally {
            logger.detachAppender(logged);
        }

        assertEquals(List.of("ERROR event=host.start_failed reason=" + reason),
            logged.list.stream().map(line -> line.getLevel() + " " + line.getFormattedMessage()).toList());
        assertEquals(List.of("runtime.bootstrap_failed, context active: false"), ends);
    }

    @Test
    void aHostWhoseContextDoesNotCloseEndsItsProcessAllTheSame() {
        IllegalStateException notClosed = new IllegalStateException("it does not close");
        NoClassDefFoundError failure = new NoClassDefFoundError("io/acme/Gone");
        List<String> ends = new ArrayList<>();
        GenericApplicationContext context = new GenericApplicationContext() {
            @Override
            protected void onClose() {
                throw notClosed;
            }
        };
        hostThatFailsWith(failure, context, end -> ends.add(end.errorCode()));

        assertSame(failure, assertThrows(NoClassDefFoundError.class, () -> RuntimeShellBootstrap.start(context)));

        assertEquals(List.of("runtime.bootstrap_failed"), ends);
        assertEquals(List.of(notClosed), List.of(failure.getSuppressed()));
    }

    /** A host that fails when it looks for its plugins. */
    private static void hostThatFailsWith(Throwable failure, GenericApplicationContext context,
            RuntimeShellFatalAction end) {
        PluginRuntimeManager manager = TestPluginRuntimes.manager(
            () -> {
                Undeclared.raise(failure);
                return List.of();
            },
            plugin -> Optional.empty(),
            new DefaultCapabilityRegistry(),
            List.of());
        RuntimeShellBootstrap bootstrap = new RuntimeShellBootstrap(TestPluginRuntimes.host(manager, end));
        context.registerBean(RuntimeShellBootstrap.class, () -> bootstrap);
        context.refresh();
    }
}
