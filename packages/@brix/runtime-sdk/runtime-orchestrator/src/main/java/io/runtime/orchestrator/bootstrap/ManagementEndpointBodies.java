/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Has a management endpoint take a body as short as a management port does, also where the host serves it on its own
 * port, and answers a longer one 413 (standard-link plan §11.1, point 4d of the 22, D400). Spring Boot reads the JSON
 * body of every call to one into a map, also of a {@code GET} by somebody it does not know. A host without a management
 * port has all of them on its own; one with such a port has the health groups there whose path it says, for the probes
 * of the platform it runs on.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
@ControllerAdvice(basePackages = "org.springframework.boot.webmvc.actuate.endpoint.web")
final class ManagementEndpointBodies extends RequestBodyAdviceAdapter {

    private static final int LONGEST = (int) ManagementPortConfiguration.LONGEST_BODY.toBytes();

    @Override
    public boolean supports(MethodParameter parameter, Type target,
                            Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type target,
                                           Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        byte[] body = message.getBody().readNBytes(LONGEST + 1);
        if (body.length > LONGEST) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(body);
            }

            @Override
            public HttpHeaders getHeaders() {
                return message.getHeaders();
            }
        };
    }
}
