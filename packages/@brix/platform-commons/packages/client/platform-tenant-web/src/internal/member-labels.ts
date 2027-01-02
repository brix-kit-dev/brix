/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { TagColor } from '@brix-sdk/runtime-sdk-api-web';

const TYPES: Readonly<Record<string, string>> = {
  OWNER: '所有者',
  ADMIN: '管理员',
  MEMBER: '成员',
};

/** What each role is for, from the one that may do least. */
export const ROLES: Readonly<Record<string, string>> = {
  MEMBER: '能用日常功能；成员名单里只看得到自己。',
  ADMIN: '还能看到全部成员，邀请、停用管理员和成员，改他们的角色。',
  OWNER: '和您一样，什么都能做，也能改您的角色、停用您。',
};

const STATUSES: Readonly<Record<string, { readonly label: string; readonly color: TagColor }>> = {
  ACTIVE: { label: '使用中', color: 'success' },
  INVITED: { label: '还没加入', color: 'info' },
  DISABLED: { label: '已停用', color: 'warning' },
  REVOKED: { label: '已移除', color: 'default' },
};

const INVITATIONS: typeof STATUSES = {
  PENDING: { label: '等对方接受', color: 'info' },
  EXPIRED: { label: '链接已过期', color: 'warning' },
};

/** The Chinese word for a role in a tenant, or the role itself when this page does not know it. */
export function memberTypeLabel(memberType: string): string {
  return TYPES[memberType] ?? memberType;
}

/** The Chinese word for a member's status and its colour, or the status itself when this page does not know it. */
export function memberStatusLabel(status: string): { readonly label: string; readonly color: TagColor } {
  return STATUSES[status] ?? { label: status, color: 'default' };
}

/** The same for an invitation that nobody has accepted yet. */
export function invitationStatusLabel(status: string): { readonly label: string; readonly color: TagColor } {
  return INVITATIONS[status] ?? { label: status, color: 'default' };
}

/** A moment in the time of whoever reads the page, to the minute. */
export function momentText(moment: string): string {
  return new Date(moment).toLocaleString('zh-CN', { dateStyle: 'short', timeStyle: 'short' });
}
