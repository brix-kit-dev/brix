/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.time.Duration;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;

/**
 * Sets up Tomcat for the time the host waits for the body of a request (standard-link plan §11.1, point 2a, D281), on
 * the host's port and on a management port of its own.
 * {@link io.runtime.orchestrator.endpoint.RequestBodyLimitFilter} limits how long the reads of a body wait in all and
 * reads and drops what a call left of it while that time lasts; Tomcat would otherwise go on reading
 * and dropping up to {@code server.tomcat.max-swallow-size} after the answer, as slowly as the caller sends, and wait
 * for the next bytes of a body as long as for a new request. So Tomcat drops nothing itself, and no wait of its for the
 * next bytes of a body is longer than the host's time, nor than its own connection timeout.
 *
 * <p>The filter counts the time of each read, and one read of a body sent in chunks lasts as long as Tomcat reads the
 * size line of the next chunk, or the trailer fields after the last, waiting for each of their bytes: a caller that
 * went on sending such a line a byte at a time kept a read, and the request's thread, as long as it liked. So Tomcat
 * takes no chunk extensions and no trailer fields, which it keeps only when a host allows them by name anyway: a size
 * line has 8 digits at most, and one read waits for 15 bytes at most, the line ending the chunk before and the line
 * ending the body included; one that waits for the 15th fails.</p>
 *
 * <p>Tomcat reads a form sent with {@code POST} and a multipart body itself, not through the filter's request, so a
 * valve of the host's engine counts the waits of those reads too ({@link TomcatBodyWaitValve}, point 2b, D282).</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
final class TomcatBodyWaits implements WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory>, Ordered {

    private final Duration timeout;

    /**
     * Creates the customizer.
     *
     * @param timeout how long the host waits for a body, in all
     */
    TomcatBodyWaits(Duration timeout) {
        this.timeout = timeout;
    }

    @Override
    public void customize(ConfigurableTomcatWebServerFactory factory) {
        factory.addConnectorCustomizers(this::customize);
        factory.addEngineValves(new TomcatBodyWaitValve(timeout));
    }

    /**
     * Sets up a connector, when it speaks HTTP/1.1.
     *
     * @param connector the connector
     */
    void customize(Connector connector) {
        if (connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> http) {
            http.setMaxSwallowSize(0);
            http.setMaxExtensionSize(0);
            // The line ending the body: Tomcat reads it with the trailer fields.
            http.setMaxTrailerSize(2);
            long wait;
            try {
                wait = Math.max(1, timeout.toMillis());
            } catch (ArithmeticException tooLong) {
                wait = Long.MAX_VALUE;
            }
            int connection = http.getConnectionTimeout();
            if (connection > 0) {
                wait = Math.min(wait, connection);
            }
            http.setConnectionUploadTimeout((int) Math.min(wait, Integer.MAX_VALUE));
            http.setDisableUploadTimeout(false);
        }
    }

    /**
     * Comes after Spring Boot's own customizer, which sets the connection timeout and the swallow size of
     * {@code server.tomcat} first.
     *
     * @return the lowest precedence
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
