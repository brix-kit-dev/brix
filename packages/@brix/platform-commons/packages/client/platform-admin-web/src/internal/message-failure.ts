/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { I18N_KEYS, type I18nTuple } from '../i18n';
import { failureText } from './failure-text';

const TEXTS = I18N_KEYS.messages;

/** What these codes mean when somebody only looks: elsewhere, one that could not be recorded has happened all the same. */
const OF_A_LOOK: Readonly<Record<string, I18nTuple>> = {
  'persistence.timeout': TEXTS.tooLong,
  'platform-admin.message_not_found': TEXTS.gone,
  'platform-admin.message_query_invalid': TEXTS.queryInvalid,
  'platform-admin.audit_write_failed': TEXTS.auditUnavailable,
};

export function lookFailureText(failure: unknown, tt: (text: I18nTuple) => string): string {
  return failureText(failure, tt, OF_A_LOOK);
}
