/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import java.util.List;

import io.brix.platform.tenant.internal.PlatformPageRequest;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * Reads the platform console's list queries. The tenant and administrator lists take typed requests that the runtime
 * has checked against their schemas before the handler (standard-link queue item 39, 39i, D271); the audit list still
 * reads its query parameters here and answers what it cannot read itself.
 */
final class PlatformReadQuerySupport {

    private static final int DEFAULT_PAGE = 0;
    private static final int DEFAULT_SIZE = 20;
    private static final int MAX_SIZE = 200;

    private PlatformReadQuerySupport() {
    }

    /**
     * Returns the tenant owner's page request for the tenant list's query, which the runtime has checked against its
     * request schema (standard-link queue item 39, 39i, D271).
     *
     * @param request the query
     * @return the page request
     */
    static PlatformPageRequest pageRequest(PlatformTenantListRequest request) {
        PageQuery query = pageQuery(request.page(), request.size(), request.sort(), request.status(), request.q());
        return new PlatformPageRequest(
            query.page(),
            query.size(),
            query.sortBy(),
            query.descending(),
            query.status(),
            query.query());
    }

    /**
     * Returns the identity owner's page request for the administrator list's query, which the runtime has checked
     * against its request schema (standard-link queue item 39, 39i, D271).
     *
     * @param request the query
     * @return the page request
     */
    static io.brix.platform.identity.internal.PlatformPageRequest identityPageRequest(PlatformAdminListRequest request) {
        PageQuery query = pageQuery(request.page(), request.size(), request.sort(), request.status(), request.q());
        return new io.brix.platform.identity.internal.PlatformPageRequest(
            query.page(),
            query.size(),
            query.sortBy(),
            query.descending(),
            query.status(),
            query.query());
    }

    private static PageQuery pageQuery(Integer page, Integer size, String sort, String status, String query) {
        // The schemas allow a page from 0 and a size from 1; a size above 200 is answered as 200, as it always was.
        SortSpec order = sortSpec(sort);
        return new PageQuery(
            page == null ? DEFAULT_PAGE : Math.max(0, page),
            size == null ? DEFAULT_SIZE : Math.max(1, Math.min(MAX_SIZE, size)),
            order.field(),
            order.descending(),
            status,
            query == null || query.isBlank() ? null : query);
    }

    static int intQuery(EndpointInvocation<?> invocation, String name, int defaultValue) {
        String value = firstQuery(invocation, name, null);
        if (value == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(name + " is invalid", ex);
        }
    }

    static String firstQuery(EndpointInvocation<?> invocation, String name, String defaultValue) {
        return invocation.queryParameters().getOrDefault(name, List.of()).stream()
            .filter(value -> value != null && !value.isBlank())
            .findFirst()
            .orElse(defaultValue);
    }

    private static SortSpec sortSpec(String value) {
        if (value == null) {
            return new SortSpec("createdAt", true);
        }
        // The schemas allow a field alone, which sorts descending, or a field and asc or desc in either case.
        String[] parts = value.split(",", 2);
        boolean descending = parts.length < 2 || !"asc".equalsIgnoreCase(parts[1]);
        return new SortSpec(parts[0], descending);
    }

    private record SortSpec(String field, boolean descending) {
    }

    private record PageQuery(
            int page,
            int size,
            String sortBy,
            boolean descending,
            String status,
            String query) {
    }
}
