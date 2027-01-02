/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { I18N_KEYS, type I18nTuple } from '../i18n';

const TEXTS = I18N_KEYS.bootstrap;

const BY_CODE: Readonly<Record<string, I18nTuple>> = {
  origin_not_allowed: TEXTS.refusedAddress,
  BFF_CSRF_REJECTED: TEXTS.refusedSession,
  'platform-identity.bootstrap_session_invalid': TEXTS.refusedSession,
  'platform-identity.bootstrap_setup_code_invalid': TEXTS.refusedCode,
  'platform-identity.bootstrap_setup_code_expired': TEXTS.refusedLate,
  'platform-identity.bootstrap_email_registered': TEXTS.refusedEmail,
  'platform-identity.bootstrap_closed': TEXTS.refusedOver,
  'platform-identity.bootstrap_disabled': TEXTS.refusedOver,
};

const BY_STATUS: Readonly<Record<number, I18nTuple>> = {
  401: TEXTS.refusedNoSession,
  404: TEXTS.refusedNotThere,
  429: TEXTS.refusedTooMany,
  503: TEXTS.refusedOutage,
};

/** What the person at the bootstrap page can do about an answer that is no success, or null when the error says it. */
export function bootstrapRefusal(error: unknown): I18nTuple | null {
  const { name, status = 0, response } = (error ?? {}) as { name?: string; status?: number; response?: unknown };
  // The BFF names the reason `error`, the runtime `errorCode`.
  const answer = (response ?? {}) as { error?: unknown; errorCode?: unknown };
  const known = BY_CODE[String(answer.errorCode ?? answer.error)] ?? BY_STATUS[status];
  if (known) return known;
  // No answer in time, an earlier attempt that still runs, or a failure that nobody has foreseen.
  return name === 'HttpError' && (status === 0 || status === 409 || status >= 500) ? TEXTS.refusedUnclear : null;
}
