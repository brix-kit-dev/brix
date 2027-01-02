/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import { I18N_KEYS, type I18nTuple } from '../i18n';
import { PLATFORM_ADMIN_ZH_CN } from './zh-CN';

const placeholders = (text: string): string[] => (text.match(/\{\{\w+\}\}/g) ?? []).sort();

describe('the Chinese texts', () => {
  const english = Object.fromEntries([I18N_KEYS.common, I18N_KEYS.admins, I18N_KEYS.tenant,
    I18N_KEYS.tenantStatus, I18N_KEYS.messages, I18N_KEYS.failure]
    .flatMap((group) => Object.values(group)).map(([key, text]: I18nTuple) => [key, text]));

  it('has every text of the pages in Chinese and of a failure, and none that is not there any more', () => {
    expect(Object.keys(PLATFORM_ADMIN_ZH_CN.resources).sort()).toEqual(Object.keys(english).sort());
  });

  it('names the same values in the same way', () => {
    for (const [key, text] of Object.entries(PLATFORM_ADMIN_ZH_CN.resources)) {
      expect(placeholders(text), key).toEqual(placeholders(english[key]));
    }
  });
});
