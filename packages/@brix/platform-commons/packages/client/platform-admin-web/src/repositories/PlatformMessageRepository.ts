/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file PlatformMessageRepository — which messages the modules sent each other, and how far each has come
 * (super-admin BRX-SA-OWNER-006). Read-only.
 *
 * The backend records each look before it answers, so an answer never comes from a cache. Only the members named here
 * go on to the page: what else an answer may hold is dropped (BRX-SA-UI-001).
 */

import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_ADMIN_API } from '../constants';
import type {
  PlatformMessageDto,
  PlatformMessageOverviewDto,
  PlatformMessagePayloadDto,
  PlatformMessageQuery,
  PlatformMessageWayDto,
} from '../types';

export interface PlatformMessageRepository {
  /** What the page opens with, or a page of older messages. */
  overview(query: PlatformMessageQuery): Promise<PlatformMessageOverviewDto>;
  /** One message and what the modules did with it. */
  way(messageId: string): Promise<PlatformMessageWayDto>;
  /** What one message says; the backend asks for a permission of its own. */
  payload(messageId: string): Promise<PlatformMessagePayloadDto>;
}

const NEVER_FROM_A_CACHE = { headers: { 'Cache-Control': 'no-cache' } };

export function createPlatformMessageRepository(
  http: HttpCapability,
): PlatformMessageRepository {
  return {
    async overview(query) {
      const answer = await http.get<PlatformMessageOverviewDto>(
        PLATFORM_ADMIN_API.MESSAGES,
        { ...query, ...NEVER_FROM_A_CACHE },
      );
      return {
        readAt: answer.readAt,
        backlog: {
          waiting: answer.backlog.waiting,
          waitingSince: answer.backlog.waitingSince,
          unfinished: answer.backlog.unfinished,
          parkedInOutboxes: answer.backlog.parkedInOutboxes,
          parkedAtSubscriptions: answer.backlog.parkedAtSubscriptions,
        },
        subscriptions: answer.subscriptions.map(({ moduleId, kind, messageType, unfinished, parked }) => (
          { moduleId, kind, messageType, unfinished, parked })),
        stopped: answer.stopped.map(
          ({ place, moduleId, messageId, messageType, tenantId, reasonCode, attempts, since }) => (
            { place, moduleId, messageId, messageType, tenantId, reasonCode, attempts, since })),
        messages: answer.messages.map(message),
        older: answer.older,
        messageTypes: answer.messageTypes,
        unread: answer.unread,
      };
    },
    async way(messageId) {
      const answer = await http.get<PlatformMessageWayDto>(
        PLATFORM_ADMIN_API.MESSAGE(messageId), NEVER_FROM_A_CACHE);
      return {
        message: message(answer.message),
        subscribers: answer.subscribers.map(({ moduleId, handling, at, reasonCode, attempts }) => (
          { moduleId, handling, at, reasonCode, attempts })),
      };
    },
    async payload(messageId) {
      const answer = await http.get<PlatformMessagePayloadDto>(
        PLATFORM_ADMIN_API.MESSAGE_PAYLOAD(messageId), NEVER_FROM_A_CACHE);
      return {
        messageId: answer.messageId,
        parts: answer.parts.map(({ text, masked }) => ({ text, masked })),
      };
    },
  };
}

function message(from: PlatformMessageDto): PlatformMessageDto {
  const {
    messageId, kind, messageType, publisher, tenantId, writtenAt, status, sentAt, stoppedAt, attempts, reasonCode, traceId,
  } = from;
  return {
    messageId, kind, messageType, publisher, tenantId, writtenAt, status, sentAt, stoppedAt, attempts, reasonCode, traceId,
  };
}
