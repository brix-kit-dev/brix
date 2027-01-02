/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file What the console sends to the endpoints of `platform-admin`, and what they answer. The names are those of the JSON
 * Schemas in that module, `META-INF/brix/schemas/platform-admin`.
 */

import type {
  PlatformAdminStatus,
  PlatformTenantStatus,
} from './constants';

/* ======================================================================== *
 * Pagination — common envelope used by list endpoints.
 * ======================================================================== */

export interface PageRequest {
  /** Zero-based page index. */
  page?: number;
  /** Page size (server caps at 200). */
  size?: number;
  /** Sort spec, e.g. `"createdAt,desc"`. */
  sort?: string;
}

export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  first: boolean;
  last: boolean;
}

/* ======================================================================== *
 * Admin — Platform-admin lifecycle DTOs
 * ======================================================================== */

/** A platform administrator; what has no value is left out. */
export interface PlatformAdminDto {
  adminId: string;
  identityId: string;
  username: string;
  email: string;
  /** Whether they are an administrator, or have been revoked. */
  status: PlatformAdminStatus;
  /** Whether their account is open: an operator may keep somebody out and leave the rest as it is. */
  identityStatus?: 'PENDING_SETUP' | 'ACTIVE' | 'LOCKED' | 'DISABLED';
  /** Whether they have a passkey, without which nobody signs in. */
  mfaEnabled: boolean;
  notes?: string;
  createdAt?: string;
  lastLoginAt?: string;
}

export interface CreatePlatformAdminRequest {
  username: string;
  email: string;
  notes?: string;
}

export interface CreatePlatformAdminResponse {
  id: string;
  identityId: string;
  setupLinkSent: boolean;
}

/** Why another administrator sets up again, and how one has made sure of them. The platform audit keeps both. */
export interface ResetPasswordRequest {
  reason: string;
  confirmation: string;
}

/** Why another one is an administrator no more. The platform audit keeps it. */
export interface RevokeAdminRequest {
  reason: string;
}

/* ======================================================================== *
 * Bootstrap — /api/platform/bootstrap/**
 * ======================================================================== */

export interface PlatformBootstrapStatusResponse {
  open: boolean;
  setupCodeExpiresAt?: string;
  completedAt?: string;
  message?: string;
}

export interface PlatformBootstrapSessionRequest {
  setupCode: string;
}

export interface PlatformBootstrapSessionResponse {
  csrfToken: string;
  expiresIn: number;
}

export interface CreateFirstPlatformAdminRequest {
  username: string;
  email: string;
  notes?: string;
}

export interface BootstrapCreateFirstAdminResponse {
  id?: string;
  identityId?: string;
  setupLinkSent: boolean;
}

/* ======================================================================== *
 * Audit — GET /api/platform/audit-logs
 * ======================================================================== */

export interface PlatformAuditLogDto {
  id: string;
  actorIdentityId: string | null;
  actorUsername: string | null;
  action: string;
  targetType: string;
  targetId: string | null;
  tenantId: string | null;
  ip: string | null;
  userAgent: string | null;
  result: 'SUCCESS' | 'FAILURE';
  reason: string | null;
  requestId: string | null;
  createdAt: string;
  /** Stable error code of a failed action. */
  errorCode?: string | null;
  /** Identity the action ran as, such as `platform-admin` or `runtime:policy:…`. */
  executionIdentity?: string | null;
  /** Registered writer of the row. */
  writer?: string | null;
}

/** The query of `GET /api/platform/audit-logs`. Records come newest first, the one order the server gives. */
export interface AuditLogQuery extends Omit<PageRequest, 'sort'> {
  actorIdentityId?: string;
  action?: string;
  result?: 'SUCCESS' | 'FAILURE';
  /** ISO-8601 lower bound (inclusive). */
  fromTime?: string;
  /** ISO-8601 upper bound (exclusive). */
  toTime?: string;
}

/* ======================================================================== *
 * License / Quota — GET /api/platform/license/quota
 * ======================================================================== */

/** A member that has no value is not there (root BRX-RS-MANIFEST-034). */
export interface InstallationQuotaDto {
  installationId: string;
  quota: number;
  used: number;
  licenseStatus: string;
  expiresAt?: string;
  canCreateTenant: boolean;
  refusalReason?: string;
  updatedAt?: string;
}

/* ======================================================================== *
 * Tenant — GET /api/platform/tenants & PATCH /status
 * ======================================================================== */

export interface PlatformTenantDto {
  id: string;
  code: string;
  name: string;
  status: PlatformTenantStatus;
  createdAt: string;
  updatedAt: string;
  ownerIdentityId: string | null;
  /** Installation-level tenant quota currently used, when exposed by backend. */
  quotaUsed: number | null;
  /** Installation-level tenant quota limit, when exposed by backend. */
  quotaLimit: number | null;
  /** License state summary for tenant creation/operation, when exposed. */
  licenseStatus: string | null;
  /** Effective tenant default locale, when exposed. */
  defaultLocale: string | null;
  /** Effective tenant default timezone, when exposed. */
  defaultTimezone: string | null;
  /** Effective tenant default theme, when exposed. */
  defaultTheme: string | null;
}

export interface TenantQuery extends PageRequest {
  status?: PlatformTenantStatus;
  /** Free-text search across `code` and `name`. */
  q?: string;
}

export interface UpdateTenantStatusRequest {
  status: 'ACTIVE' | 'DISABLED';
  /** One line, for the audit of the tenant. */
  reason: string;
}

/**
 * Request body for POST /api/platform/tenants.
 *
 * - `code` must match `^[a-z][a-z0-9]*(-[a-z0-9]+)*$` (2–64 chars).
 * - `name` is the human-readable display name (1–256 chars).
 *
 * The tenant is created in PENDING_ACTIVATION status and becomes active when
 * its first owner accepts the invitation.
 */
export interface CreatePlatformTenantRequest {
  code: string;
  name: string;
}

export interface FirstOwnerInvitationDto {
  invitationId: string;
  tenantId: string;
  inviteeEmail: string;
  status: 'PENDING' | 'ACCEPTED' | 'REVOKED' | 'EXPIRED' | string;
  expiresAt: string | null;
}

export interface CreateFirstOwnerInvitationRequest {
  inviteeEmail: string;
  locale?: string;
}

export interface ResendFirstOwnerInvitationRequest {
  locale?: string;
}

/* ======================================================================== *
 * Messages between modules (super-admin BRX-SA-OWNER-006). Numbers of messages
 * and tenants are text: a JavaScript number would change the last digits. A
 * member that is not there has no value now; it does not mean 0.
 * ======================================================================== */

/** An event, or a command that asks one other module to do something. */
export type PlatformMessageKind = 'EVENT' | 'COMMAND';

/** How far a message has come: not at Kafka yet, at Kafka, could not be sent, or given up by an operator. */
export type PlatformMessageStatus = 'WAITING' | 'SENT' | 'PARKED' | 'DISCARDED';

export interface PlatformMessageDto {
  messageId: string;
  kind: PlatformMessageKind;
  messageType: string;
  /** The module that sent it. */
  publisher: string;
  /** Not there for a message of the platform. */
  tenantId?: string;
  writtenAt: string;
  status: PlatformMessageStatus;
  sentAt?: string;
  /** When it was parked or discarded. */
  stoppedAt?: string;
  attempts: number;
  reasonCode?: string;
  traceId?: string;
}

export interface PlatformMessageSubscriptionDto {
  moduleId: string;
  kind: PlatformMessageKind;
  messageType: string;
  /** At most: while one is not finished, those after it count as well. Not there while Kafka does not tell. */
  unfinished?: number;
  /** Not there while the host does not know it. */
  parked?: number;
}

export interface PlatformStoppedMessageDto {
  /** In the outbox of the module that sends it, or at a module that takes it. */
  place: 'OUTBOX' | 'SUBSCRIPTION';
  moduleId: string;
  /** Not there for a record at Kafka that is no message. */
  messageId?: string;
  messageType?: string;
  tenantId?: string;
  reasonCode?: string;
  attempts: number;
  since: string;
}

export interface PlatformMessageOverviewDto {
  readAt: string;
  /** Each number is there only while the host knows it of every module. */
  backlog: {
    waiting?: number;
    waitingSince?: string;
    unfinished?: number;
    parkedInOutboxes?: number;
    parkedAtSubscriptions?: number;
  };
  subscriptions: PlatformMessageSubscriptionDto[];
  stopped: PlatformStoppedMessageDto[];
  messages: PlatformMessageDto[];
  /** Asks for the page after this one, as `olderThan`; not there after the last one. */
  older?: string;
  messageTypes: string[];
  /** The modules whose outbox could not be read: what waits there is not in the answer. */
  unread: string[];
}

/** Which messages the list holds; the numbers above it are always about all. */
export interface PlatformMessageQuery {
  messageType?: string;
  status?: PlatformMessageStatus;
  messageId?: string;
  /** ISO-8601 with an offset. */
  writtenBefore?: string;
  olderThan?: string;
}

/** What a module did with a message. RECORDED does not say that it succeeded: a discarded event leaves a record, too. */
export type PlatformMessageHandling =
  | 'RECORDED' | 'SUCCEEDED' | 'DUPLICATE' | 'CONFLICT' | 'REJECTED' | 'DISCARDED' | 'PARKED' | 'NONE' | 'UNKNOWN';

export interface PlatformMessageWayDto {
  message: PlatformMessageDto;
  subscribers: Array<{
    moduleId: string;
    handling: PlatformMessageHandling;
    at?: string;
    reasonCode?: string;
    attempts: number;
  }>;
}

/** What a message says: JSON text in pieces, to show as they are. A piece is text, or stands for a value not shown. */
export interface PlatformMessagePayloadDto {
  messageId: string;
  parts: Array<{ text?: string; masked?: string }>;
}
