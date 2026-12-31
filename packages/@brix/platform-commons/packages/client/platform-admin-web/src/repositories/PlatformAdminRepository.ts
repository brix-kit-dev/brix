/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file PlatformAdminRepository — who administers the platform, and what one administrator does to another (super-admin
 * §6, §8.2).
 */

import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_ADMIN_API } from '../constants';
import type {
  CreatePlatformAdminRequest,
  CreatePlatformAdminResponse,
  Page,
  PageRequest,
  PlatformAdminDto,
  ResetPasswordRequest,
  RevokeAdminRequest,
} from '../types';

/**
 * The key of a write tells a retry from another one: the backend gives a repeated call the first answer. A write that
 * somebody else has answered, such as a gateway with a page of its own, rejects like one without an answer.
 */
export interface PlatformAdminRepository {
  list(query: PageRequest): Promise<Page<PlatformAdminDto>>;
  create(req: CreatePlatformAdminRequest, idempotencyKey: string): Promise<CreatePlatformAdminResponse>;
  resetPassword(id: string, req: ResetPasswordRequest, idempotencyKey: string): Promise<void>;
  revoke(id: string, req: RevokeAdminRequest, idempotencyKey: string): Promise<void>;
}

export function createPlatformAdminRepository(
  http: HttpCapability,
): PlatformAdminRepository {
  return {
    async list(query) {
      // Who may sign in is never told from a cache.
      const { content, page, size, totalElements, totalPages, first, last } = await http.get<Page<PlatformAdminDto>>(
        PLATFORM_ADMIN_API.ADMINS,
        { ...query, headers: { 'Cache-Control': 'no-cache' } },
      );
      return { content: content.map(administrator), page, size, totalElements, totalPages, first, last };
    },
    async create(req, idempotencyKey) {
      const response = await http.request<CreatePlatformAdminResponse>({
        url: PLATFORM_ADMIN_API.ADMINS,
        method: 'POST',
        data: req,
        headers: { 'Idempotency-Key': idempotencyKey },
      });
      const { id, identityId, setupLinkSent } = response.data;
      requireOurs(setupLinkSent === true);
      return { id, identityId, setupLinkSent };
    },
    async resetPassword(id, req, idempotencyKey) {
      const { status } = await http.request<void>({
        url: PLATFORM_ADMIN_API.ADMIN_RESET_PASSWORD(id),
        method: 'POST',
        data: req,
        headers: { 'Idempotency-Key': idempotencyKey },
      });
      requireOurs(status === 204);
    },
    async revoke(id, req, idempotencyKey) {
      const { status } = await http.request<void>({
        url: PLATFORM_ADMIN_API.ADMIN_REVOKE(id),
        method: 'PATCH',
        data: req,
        headers: { 'Idempotency-Key': idempotencyKey },
      });
      requireOurs(status === 204);
    },
  };
}

function requireOurs(answer: boolean): void {
  if (!answer) throw new TypeError('not the answer of the platform');
}

/** Only what is named here goes on to the page (BRX-SA-UI-001). */
function administrator({
  adminId, identityId, username, email, status, identityStatus, mfaEnabled, notes, createdAt, lastLoginAt,
}: PlatformAdminDto): PlatformAdminDto {
  return { adminId, identityId, username, email, status, identityStatus, mfaEnabled, notes, createdAt, lastLoginAt };
}
