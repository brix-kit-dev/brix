/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.endpoint;

/**
 * Which page of the open invitations the caller wants.
 *
 * @param page the page, from 1; {@code null} for the first
 * @param size invitations a page; {@code null} for the usual number
 */
public record MemberInvitationListRequest(Integer page, Integer size) {
}
