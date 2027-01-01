/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.event;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.brix.platform.tenant.service.InviteeService;
import io.runtime.sdk.event.identity.FirstOwnerInviteeSetupCompletedEvent;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.EventInvocation;

/**
 * Sends the pending invitations of an invitee, a tenant's first owner or a later member, once the identity owner has
 * committed the invitee's setup.
 *
 * <p>Bound for the manifest subscription {@code first-owner-invitee-setup}. The runtime delivers
 * the fact from the identity owner's outbox after the identity commit (P4 design §4.3), records
 * {@code (handlerId, eventId)} in {@code platform_tenant_inbox} and runs this handler in the same
 * platform-tenant unit of work, scoped to that identity's pending invitations (multi-tenant §6.4,
 * {@code first-owner-invitee-setup-fanout}); the handler neither opens a transaction nor
 * chooses a tenant. A failed resend is retried and then parked.</p>
 */
public final class FirstOwnerInviteeSetupCompletedHandler implements EventHandler<FirstOwnerInviteeSetupCompletedEvent> {

    private final InviteeService invitees;

    public FirstOwnerInviteeSetupCompletedHandler(InviteeService invitees) {
        this.invitees = Objects.requireNonNull(invitees, "invitees must not be null");
    }

    @Override
    public CompletionStage<Void> handle(EventInvocation<FirstOwnerInviteeSetupCompletedEvent> invocation) {
        invitees.sendPendingAfterSetup(invocation.event().payload().identityId());
        return CompletableFuture.completedFuture(null);
    }
}
