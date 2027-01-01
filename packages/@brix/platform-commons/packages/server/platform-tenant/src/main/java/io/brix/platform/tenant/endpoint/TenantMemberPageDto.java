/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * A page of the members that the caller may see: the platform's {@link io.runtime.sdk.page.Page}, with the scope.
 *
 * @param scope whom the list covers: everybody in the tenant ({@code TENANT}), or the caller alone ({@code SELF})
 * @param items the members, the first who joined on top
 * @param page the page, from 1
 * @param size members a page
 * @param total how many members the list covers
 */
public record TenantMemberPageDto(
        String scope,
        List<Member> items,
        int page,
        int size,
        long total) {

    public TenantMemberPageDto {
        items = List.copyOf(items);
    }

    /**
     * A member of the tenant.
     *
     * @param memberId the member's id
     * @param email the address of their account; {@code null}, which the answer leaves out, when there is none any more
     * @param memberType their role
     * @param status whether they are in use here
     * @param joinedAt when they joined
     * @param self whether this is the caller
     */
    public record Member(
            String memberId,
            String email,
            String memberType,
            String status,
            OffsetDateTime joinedAt,
            boolean self) {
    }
}
