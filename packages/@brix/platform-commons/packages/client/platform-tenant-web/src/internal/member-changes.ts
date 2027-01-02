/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { TenantMemberDto } from '../types';
import { refusalText } from './failure-text';

/** What the dialogs say that change a member. */

const REFUSALS: Readonly<Record<string, string>> = {
  'platform-tenant.owner_only': '只有所有者才能任命所有者、改所有者。您或对方的角色可能刚刚改了。请关上这个窗口，刷新名单。',
  'platform-tenant.last_owner_protected': '租户里至少要有一位在用的所有者，这是最后一位。请先让另一位在用的成员当所有者；已停用的要先恢复。',
  'platform-tenant.caller_changed': '这次没有做：您自己的角色刚刚改了，或者您被停用了。请刷新整个页面。',
  'platform-tenant.member_not_found': '找不到这位成员了。请关上这个窗口，刷新名单。',
};

/** What somebody hears who changes themselves: the try before may have done it, and its answer got lost. */
const REFUSALS_OF_ONESELF: Readonly<Record<string, string>> = {
  ...REFUSALS,
  'endpoint.permission_denied': '您的角色可能已经改了。请关上这个窗口，看看名单。',
};

/** Why a member has not been changed; `null` when nothing has failed. */
export function memberRefusal(failure: unknown, { self }: TenantMemberDto): string | null {
  return refusalText(failure, self ? REFUSALS_OF_ONESELF : REFUSALS);
}

/** Whom a sentence is about, up to the word that follows. */
export function nameOf({ self, email }: TenantMemberDto): string {
  if (self) return '您';
  return email ? `${email} ` : '这位成员';
}
