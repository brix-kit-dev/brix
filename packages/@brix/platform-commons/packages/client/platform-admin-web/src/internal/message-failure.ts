/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { I18N_KEYS, type I18nTuple } from '../i18n';
import { failureText } from './failure-text';

const TEXTS = I18N_KEYS.messages;

/** A look at tenants or messages that could not be recorded. Elsewhere, what could not be recorded has happened all the same. */
export const UNRECORDED_LOOK: Readonly<Record<string, I18nTuple>> = {
  'platform-admin.audit_write_failed': TEXTS.auditUnavailable,
};

/** What these codes mean to somebody who looks at messages. */
const OF_A_LOOK: Readonly<Record<string, I18nTuple>> = {
  'persistence.timeout': TEXTS.tooLong,
  'platform-admin.message_not_found': TEXTS.gone,
  'platform-admin.message_query_invalid': TEXTS.queryInvalid,
  ...UNRECORDED_LOOK,
};

export function lookFailureText(failure: unknown, tt: (text: I18nTuple) => string): string {
  return failureText(failure, tt, OF_A_LOOK);
}
