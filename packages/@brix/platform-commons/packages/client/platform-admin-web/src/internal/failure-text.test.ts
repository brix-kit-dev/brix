/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import { failureText } from './failure-text';
import type { I18nTuple } from '../i18n';

const english = ([, text]: I18nTuple): string => text;

function answered(status: number, response?: unknown): Error {
  return Object.assign(new Error(`HTTP ${status}: `), { name: 'HttpError', status, response });
}

describe('failureText', () => {
  it('says what has happened, and what an operator finds it by', () => {
    const trace = '4bf92f3577b34da6a3ce929d0e0e4736';
    const failure = answered(500, { errorCode: 'platform.unknown', message: 'platform.unknown', traceId: trace });

    expect(failureText(failure, english)).toBe(
      `The server could not do this. Try again in a moment. (platform.unknown, trace ${trace})`,
    );
  });

  it('never shows a bare status', () => {
    for (const status of [400, 401, 403, 404, 409, 422, 429, 500, 502, 503, 504]) {
      const said = failureText(answered(status, '<html>of a proxy</html>'), english);

      expect(said).toMatch(/^[A-Z].*\. \(HTTP \d{3}\)$/);
    }
    expect(failureText(answered(404), english)).toMatch(/^This is not there/);
    expect(failureText(answered(404, { success: false, code: 'PLATFORM-B-001' }), english), 'of the host itself')
      .toMatch(/^This is not there.*\. \(PLATFORM-B-001\)$/);
    expect(failureText(answered(403), english)).toMatch(/^You are not allowed/);
  });

  it('has its own words for what the person can put right', () => {
    const taken = answered(409, { errorCode: 'platform-tenant.tenant_code_exists', traceId: 'a trace' });
    const administrator = answered(409, {
      errorCode: 'platform-tenant.first_owner_invitee_identity_not_eligible',
    });

    expect(failureText(taken, english)).toBe('Another tenant has this code already. Choose another one.');
    expect(failureText(administrator, english)).toMatch(/^This address cannot be invited\./);
    expect(failureText(answered(401, { errorCode: 'auth.step_up_required' }), english))
      .toMatch(/^This has not been done, because nobody has confirmed that it is you\./);
  });

  it('leaves what the host has said of it', () => {
    const outage = Object.assign(answered(503, { errorCode: 'BFF_SESSION_UNAVAILABLE' }), {
      message: 'Not available just now, please try again later.',
    });

    expect(failureText(outage, english)).toBe(
      'Not available just now, please try again later. (BFF_SESSION_UNAVAILABLE)',
    );
  });

  it('says that no answer came', () => {
    const timeout = Object.assign(new Error('Request timeout after 30000ms'), { name: 'HttpError' });

    expect(failureText(timeout, english)).toMatch(/^The server did not answer\./);
  });

  it('leaves what the page itself refuses as it is', () => {
    expect(failureText(new Error('The setup link was not sent'), english)).toBe('The setup link was not sent');
    expect(failureText('nothing chosen', english)).toBe('nothing chosen');
  });
});
