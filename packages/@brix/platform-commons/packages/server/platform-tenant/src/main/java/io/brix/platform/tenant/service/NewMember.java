/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.service;

import io.brix.platform.tenant.core.IdGenerator;
import io.brix.platform.tenant.entity.BizUserProfile;
import io.brix.platform.tenant.entity.TenantMember;
import io.brix.platform.tenant.enums.TenantMemberType;
import io.brix.platform.tenant.repository.BizUserProfileRepository;
import io.brix.platform.tenant.repository.TenantMemberRepository;

/** A new member of a tenant and their profile, which come into being together (multi-tenant §5.3, §5.7). */
record NewMember(TenantMember member, BizUserProfile profile) {

    static NewMember add(
            TenantMemberRepository members,
            BizUserProfileRepository profiles,
            IdGenerator ids,
            long tenantId,
            long identityId,
            TenantMemberType role) {
        TenantMember member = new TenantMember(tenantId, identityId, role);
        member.setId(ids.nextId());
        member = members.save(member);
        // The profile's row refers to the member's.
        members.flush();
        BizUserProfile profile = new BizUserProfile();
        profile.setId(ids.nextId());
        profile.setTenantId(tenantId);
        profile.setMemberId(member.getId());
        return new NewMember(member, profiles.save(profile));
    }
}
