/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.tenant.service.MemberInvitationService;
import io.brix.platform.tenant.service.MemberInvitationView;
import io.runtime.sdk.page.Page;
import io.runtime.sdk.page.PageRequest;
import io.runtime.sdk.plugin.AccessScope;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.EndpointInvocation;

/**
 * The invitations of the calling staff member's tenant that are still open. They belong to the list of its members, so
 * the same permission shows them: a plain member, who sees only themselves there, has none to see.
 */
public final class ListMemberInvitationsHandler
        implements EndpointHandler<MemberInvitationListRequest, Page<MemberInvitationDto>> {

    private static final String PERMISSION = "tenant:member:read";

    private final MemberInvitationService invitations;

    public ListMemberInvitationsHandler(MemberInvitationService invitations) {
        this.invitations = Objects.requireNonNull(invitations, "invitations must not be null");
    }

    @Override
    public CompletionStage<Page<MemberInvitationDto>> handle(
            EndpointInvocation<MemberInvitationListRequest> invocation) {
        long tenantId = Long.parseLong(invocation.scope().tenantId().orElseThrow());
        AccessScope scope = invocation.access().scopeOf(PERMISSION).orElseThrow();
        MemberInvitationListRequest asked = invocation.body();
        PageRequest page = PageRequest.of(asked.page(), asked.size(), null);
        Page<MemberInvitationView> open = invitations.open(tenantId, scope, page);
        return CompletableFuture.completedFuture(
            Page.of(page, open.items().stream().map(MemberInvitationDto::of).toList(), open.total()));
    }
}
