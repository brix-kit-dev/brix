/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

/**
 * One invitation of the caller's tenant, which the path names.
 *
 * @param invitationId the invitation's id
 */
public record MemberInvitationRequest(long invitationId) {
}
