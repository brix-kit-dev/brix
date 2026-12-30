/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it, vi } from 'vitest';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createPlatformMessageRepository } from './PlatformMessageRepository';

const NEVER_FROM_A_CACHE = { headers: { 'Cache-Control': 'no-cache' } };
const MESSAGE = {
  messageId: '7291290e-2f68-40c6-95dd-fe8b84564e7e',
  kind: 'EVENT',
  messageType: 'TenantFirstOwnerAccepted',
  publisher: 'platform-tenant',
  tenantId: '1057243065040769025',
  writtenAt: '2026-12-30T10:26:29Z',
  status: 'SENT',
  sentAt: '2026-12-30T10:26:30Z',
  attempts: 1,
  traceId: '77ae6d0774738a33b6e077a1671e1229',
};

function answering(answer: unknown) {
  const get = vi.fn().mockResolvedValue(answer);
  return { get, repository: createPlatformMessageRepository({ get } as unknown as HttpCapability) };
}

describe('PlatformMessageRepository', () => {
  it('asks for the overview with its query, and never takes it from a cache: each look is recorded', async () => {
    const overview = {
      readAt: '2026-12-30T10:30:00Z',
      backlog: { waiting: 1, waitingSince: '2026-12-30T10:26:29Z', parkedInOutboxes: 0 },
      subscriptions: [{ moduleId: 'platform-audit', kind: 'EVENT', messageType: 'IdentityAuditFactRecorded', parked: 0 }],
      stopped: [{ place: 'SUBSCRIPTION', moduleId: 'platform-audit', attempts: 0, since: '2026-12-30T10:20:00Z' }],
      messages: [MESSAGE],
      older: 'platform-tenant:7',
      messageTypes: ['TenantFirstOwnerAccepted'],
      unread: ['brix-app-tenant'],
    };
    const { get, repository } = answering(overview);

    expect(await repository.overview({ status: 'SENT', olderThan: 'platform-tenant:9' })).toEqual(overview);
    expect(get).toHaveBeenCalledWith('/platform/messages',
      { status: 'SENT', olderThan: 'platform-tenant:9', ...NEVER_FROM_A_CACHE });
  });

  it('gives the page nothing that it does not name, should an answer hold it (super-admin BRX-SA-UI-001)', async () => {
    const leaking = { ...MESSAGE, payload: { patientName: 'a name' }, partitionKey: 'patient-7' };

    const { messages } = await answering({
      readAt: '', backlog: { partitionKey: 'patient-7' }, subscriptions: [], messageTypes: [], unread: [],
      stopped: [{ place: 'OUTBOX', moduleId: 'm', attempts: 1, since: '', payload: 'a name' }], messages: [leaking],
    }).repository.overview({}).then((overview) => {
      expect(JSON.stringify(overview)).not.toMatch(/a name|patient-7/);
      return overview;
    });
    const way = await answering({ message: leaking, subscribers: [{ moduleId: 'm', handling: 'NONE', attempts: 0, payload: 'a name' }] })
      .repository.way(MESSAGE.messageId);

    expect(messages).toEqual([MESSAGE]);
    expect(way).toEqual({ message: MESSAGE, subscribers: [{ moduleId: 'm', handling: 'NONE', attempts: 0 }] });
  });

  it('asks for one message and for what it says at an address of its own', async () => {
    const payload = { messageId: 'a/b', parts: [{ text: '{"orderId":1057243065040769025}' }, { masked: 'personal' }] };
    const { get, repository } = answering(payload);

    expect(await repository.payload('a/b'), 'the text stays as it came: no number of it is read').toEqual(payload);
    expect(get).toHaveBeenCalledWith('/platform/messages/a%2Fb/payload', NEVER_FROM_A_CACHE);

    const one = answering({ message: MESSAGE, subscribers: [] });
    await one.repository.way(MESSAGE.messageId);
    expect(one.get).toHaveBeenCalledWith(`/platform/messages/${MESSAGE.messageId}`, NEVER_FROM_A_CACHE);
  });
});
