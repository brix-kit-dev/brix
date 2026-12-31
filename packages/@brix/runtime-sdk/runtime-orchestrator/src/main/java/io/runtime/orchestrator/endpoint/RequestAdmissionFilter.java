/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

import io.runtime.orchestrator.invocation.RunningCall;

/**
 * Bounds what a request reads from the database before its endpoint is called, which is what checking its session at a
 * console and its token takes: {@link RunningCall#ADMISSION} in all (waits and connections design §3.1, D387). Without it
 * such a read waited for a connection as long as the pool lets it, half a minute, and then the caller learnt nothing
 * useful. When the time is up the read's connection is taken back as an endpoint's is, and the read fails as one that did
 * not reach the database, which the filter that reads answers 503.
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
public final class RequestAdmissionFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try (RunningCall.Admission admission = RunningCall.admission()) {
            chain.doFilter(request, response);
        }
    }
}
