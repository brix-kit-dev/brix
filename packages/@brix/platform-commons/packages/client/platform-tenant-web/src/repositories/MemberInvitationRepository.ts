/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file MemberInvitationRepository — the invitations that the staff of the tenant has sent and nobody has accepted yet
 * (multi-tenant §5.5, §5.7). The server decides who may do what. Each change has a key: the server does the same change
 * with the same key once, however often it is sent.
 */

import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_TENANT_API } from '../constants';
import type { InviteeDto, MemberInvitationDto, PageDto } from '../types';

export interface MemberInvitationRepository {
  /** One page of those that are open, from 1, the newest on top. It never comes from a cache. */
  list(page: number, size: number): Promise<PageDto<MemberInvitationDto>>;
  /** Invites an address and sends it the link. */
  invite(invitee: InviteeDto, idempotencyKey: string): Promise<MemberInvitationDto>;
  /** Sends a new link; the earlier one works no more. */
  resend(invitationId: string, idempotencyKey: string): Promise<MemberInvitationDto>;
  /** Ends an invitation, whose link works no more. */
  revoke(invitationId: string, idempotencyKey: string): Promise<void>;
}

export function createMemberInvitationRepository(http: HttpCapability): MemberInvitationRepository {
  const url = PLATFORM_TENANT_API.MEMBER_INVITATIONS;
  return {
    async list(page, size) {
      const { data } = await http.request<PageDto<MemberInvitationDto>>({
        url, method: 'GET', params: { page, size }, headers: { 'Cache-Control': 'no-cache' },
      });
      return { items: data.items.map(invitation), page: data.page, size: data.size, total: data.total };
    },
    async invite({ email, role }, idempotencyKey) {
      const { data } = await http.request<MemberInvitationDto>({
        url, method: 'POST', data: { email, role }, headers: { 'Idempotency-Key': idempotencyKey },
      });
      return invitation(data);
    },
    async resend(invitationId, idempotencyKey) {
      const { data } = await http.request<MemberInvitationDto>({
        url: `${url}/${encodeURIComponent(invitationId)}/resend`,
        method: 'POST',
        headers: { 'Idempotency-Key': idempotencyKey },
      });
      return invitation(data);
    },
    async revoke(invitationId, idempotencyKey) {
      await http.request<void>({
        url: `${url}/${encodeURIComponent(invitationId)}`,
        method: 'DELETE',
        headers: { 'Idempotency-Key': idempotencyKey },
      });
    },
  };
}

function invitation(
  { invitationId, email, role, status, createdAt, expiresAt }: MemberInvitationDto,
): MemberInvitationDto {
  return { invitationId, email, role, status, createdAt, expiresAt };
}
