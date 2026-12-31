/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { I18N_KEYS, type I18nTuple } from '../i18n';

const TEXTS = I18N_KEYS.failure;

const BY_CODE: Readonly<Record<string, I18nTuple>> = {
  // The console has asked for it already: this is what the page hears when nobody did.
  'auth.step_up_required': TEXTS.notConfirmed,
  'platform-tenant.tenant_code_exists': I18N_KEYS.tenant.codeExists,
  'platform-tenant.first_owner_invitee_identity_not_eligible': I18N_KEYS.tenant.inviteeNotEligible,
};

const BY_STATUS: Readonly<Record<number, I18nTuple>> = {
  401: TEXTS.signedOut,
  403: TEXTS.notAllowed,
  404: TEXTS.notThere,
  409: TEXTS.changed,
  429: TEXTS.tooMany,
};

/** The message of an answer that nobody has put into words. */
const BARE_STATUS = /^HTTP \d{3}\b/;

/**
 * What a page says of a request that failed. An answer names a stable code, and one of the runtime the call's trace as
 * well, by which an operator finds the call in the log; its message is for them, too. What the web host has said of the
 * failure in words stays: it knows more, such as that the session is another one by now.
 *
 * @param own what this page says of a code that means something of its own here
 * @param unclear what a write with an Idempotency-Key says when nobody knows whether it has been done: no answer came, or
 *                the server failed and does not say. Such a write names the code of every failure of the server, since
 *                the operators may be asked about it
 */
export function failureText(
  failure: unknown, tt: (text: I18nTuple) => string, own: Readonly<Record<string, I18nTuple>> = {}, unclear?: I18nTuple,
): string {
  const { name, message = '', status = 0, response } = (failure ?? {}) as {
    name?: string; message?: string; status?: number; response?: unknown;
  };
  if (name !== 'HttpError') {
    // What a page refuses by itself is a plain error in words of its own. Another one is a fault, whose message says
    // nothing to whoever reads the page.
    const fault = failure instanceof Error && name !== 'Error';
    return fault ? tt(unclear ?? TEXTS.serverFailed) : message || String(failure);
  }
  if (status === 0) {
    return tt(unclear ?? TEXTS.noAnswer);
  }
  const answer = (response ?? {}) as { errorCode?: string; code?: string; traceId?: string };
  // The runtime's name for it, and the host's own.
  const code = answer.errorCode ?? answer.code;
  const known = code === undefined ? undefined : own[code] ?? BY_CODE[code];
  const failed = status >= 500;
  if (known && !(failed && unclear)) {
    return tt(known);
  }
  const words = known ?? (failed ? unclear : undefined)
    ?? (BARE_STATUS.test(message) ? BY_STATUS[status] ?? (failed ? TEXTS.serverFailed : TEXTS.refused) : undefined);
  const said = words ? tt(words) : message;
  return `${said} (${code ?? `HTTP ${status}`}${answer.traceId ? `, trace ${answer.traceId}` : ''})`;
}
