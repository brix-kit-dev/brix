/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant;

import java.util.concurrent.atomic.AtomicReference;

import io.brix.platform.tenant.endpoint.AcceptFirstOwnerInvitationHandler;
import io.brix.platform.tenant.endpoint.ChangeMemberRoleHandler;
import io.brix.platform.tenant.endpoint.ChangeMemberStatusHandler;
import io.brix.platform.tenant.endpoint.InviteMemberHandler;
import io.brix.platform.tenant.endpoint.ListMemberInvitationsHandler;
import io.brix.platform.tenant.endpoint.ListTenantMembersHandler;
import io.brix.platform.tenant.endpoint.ResendMemberInvitationHandler;
import io.brix.platform.tenant.endpoint.RevokeMemberInvitationHandler;
import io.brix.platform.tenant.endpoint.TenantSessionHandler;
import io.brix.platform.tenant.event.FirstOwnerInviteeSetupCompletedHandler;
import io.brix.platform.tenant.event.TenantFirstOwnerAcceptedProjectionHandler;
import io.brix.platform.tenant.query.TenantReferenceQueryHandler;
import io.brix.platform.tenant.repository.PlatformTenantFirstOwnerProjectionRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;
import io.brix.platform.tenant.repository.TenantPrincipalRepository;
import io.brix.platform.tenant.service.JpaFirstOwnerProjectionWriter;
import io.brix.platform.tenant.service.InviteeService;
import io.brix.platform.tenant.service.MemberInvitationService;
import io.brix.platform.tenant.service.TenantMemberService;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;

/**
 * Runtime Shell plugin provider for the platform tenant Data Owner.
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public final class PlatformTenantPlugin implements BrixPlugin {

    public static final String ENDPOINT_FIRST_OWNER_ACCEPT = "platform-tenant.first-owner.accept.v1";
    public static final String ENDPOINT_TENANT_SESSION = "platform-tenant.session.v1";
    public static final String ENDPOINT_TENANT_MEMBERS = "platform-tenant.members.list.v1";
    public static final String ENDPOINT_TENANT_MEMBER_ROLE = "platform-tenant.members.change-role.v1";
    public static final String ENDPOINT_TENANT_MEMBER_STATUS = "platform-tenant.members.change-status.v1";
    public static final String ENDPOINT_MEMBER_INVITATIONS = "platform-tenant.member-invitations.list.v1";
    public static final String ENDPOINT_MEMBER_INVITATION_CREATE = "platform-tenant.member-invitations.create.v1";
    public static final String ENDPOINT_MEMBER_INVITATION_RESEND = "platform-tenant.member-invitations.resend.v1";
    public static final String ENDPOINT_MEMBER_INVITATION_REVOKE = "platform-tenant.member-invitations.revoke.v1";
    public static final String HANDLER_FIRST_OWNER_INVITEE_SETUP = "first-owner-invitee-setup.v1";
    public static final String HANDLER_FIRST_OWNER_PROJECTION = "tenant-first-owner-projection.v1";
    /** The handler of the typed query {@code platform-tenant.tenant-reference} (multi-tenant T-7). */
    public static final String QUERY_TENANT_REFERENCE = "platform-tenant.tenant-reference.v1";

    private final AtomicReference<BrixHealth> health = new AtomicReference<>(BrixHealth.unknown("Not started"));

    @Override
    public void configure(PluginBootstrapContext bootstrap) {
        // Root BRX-RS-MANIFEST-019: each handler gets what it needs from the context its factory receives.
        bootstrap.bindEndpointHandlerFactory(
            ENDPOINT_FIRST_OWNER_ACCEPT,
            context -> new AcceptFirstOwnerInvitationHandler(context.require(InviteeService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_TENANT_SESSION, context -> new TenantSessionHandler());
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_TENANT_MEMBERS,
            context -> new ListTenantMembersHandler(context.require(TenantMemberService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_TENANT_MEMBER_ROLE,
            context -> new ChangeMemberRoleHandler(context.require(TenantMemberService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_TENANT_MEMBER_STATUS,
            context -> new ChangeMemberStatusHandler(context.require(TenantMemberService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_MEMBER_INVITATIONS,
            context -> new ListMemberInvitationsHandler(context.require(MemberInvitationService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_MEMBER_INVITATION_CREATE,
            context -> new InviteMemberHandler(context.require(MemberInvitationService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_MEMBER_INVITATION_RESEND,
            context -> new ResendMemberInvitationHandler(context.require(MemberInvitationService.class)));
        bootstrap.bindEndpointHandlerFactory(ENDPOINT_MEMBER_INVITATION_REVOKE,
            context -> new RevokeMemberInvitationHandler(context.require(MemberInvitationService.class)));
        bootstrap.bindEventHandlerFactory(
            HANDLER_FIRST_OWNER_INVITEE_SETUP,
            context -> new FirstOwnerInviteeSetupCompletedHandler(context.require(InviteeService.class)));
        bootstrap.bindEventHandlerFactory(
            HANDLER_FIRST_OWNER_PROJECTION,
            context -> new TenantFirstOwnerAcceptedProjectionHandler(new JpaFirstOwnerProjectionWriter(
                context.require(PersistenceCapability.class).repository(PlatformTenantFirstOwnerProjectionRepository.class))));
        bootstrap.bindQueryHandlerFactory(QUERY_TENANT_REFERENCE, context -> {
            PersistenceCapability persistence = context.require(PersistenceCapability.class);
            return new TenantReferenceQueryHandler(persistence.repository(TenantMemberRepository.class),
                persistence.repository(TenantPrincipalRepository.class));
        });
    }

    @Override
    public void onStart(PluginContext context) {
        health.set(BrixHealth.up());
    }

    @Override
    public void onStop() {
        health.set(BrixHealth.down("Stopped"));
    }

    @Override
    public BrixHealth health() {
        return health.get();
    }
}
