/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.brix.platform.tenant.endpoint;

import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;

import io.brix.platform.tenant.service.AcceptedInvitation;

/** What the acceptance entry answers, for a first owner and for a later member. */
public record FirstOwnerAcceptanceDto(
        @JsonSerialize(using = ToStringSerializer.class)
        Long tenantId,
        @JsonSerialize(using = ToStringSerializer.class)
        Long memberId,
        @JsonSerialize(using = ToStringSerializer.class)
        Long profileId,
        String tenantStatus) {

    static FirstOwnerAcceptanceDto from(AcceptedInvitation accepted) {
        return new FirstOwnerAcceptanceDto(
            accepted.tenantId(),
            accepted.memberId(),
            accepted.profileId(),
            accepted.tenantStatus().name());
    }
}
