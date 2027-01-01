/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { MemberInvitationDto } from '../types';
import { failureText } from './failure-text';
import { momentText } from './member-labels';

const CANNOT_SEND = '系统还没有设好寄邮件，所以什么都没有改。请找平台的运维。';
const NOT_SENT = '邮件没有寄出去，所以什么都没有改。请稍后再试。';
const UNCLEAR = '不知道有没有做成。请再按一次，同样的内容不会做两遍。';

const REFUSALS: Readonly<Record<string, string>> = {
  'platform-tenant.owner_only': '给所有者的邀请，只有所有者能发、能改。这个邮箱已经有这样一张的话，请找所有者处理。',
  'platform-tenant.already_member': '这个邮箱的主人已经在成员名单里了。',
  'platform-tenant.member_invitation_exists': '这个邮箱已经有一张还没接受的邀请。要再寄一次，请在名单里重发。',
  'platform-tenant.member_invitation_not_pending': '这张邀请已经被接受，或者已经撤销了。',
  'platform-tenant.member_invitation_not_found': '找不到这张邀请了。',
  'platform-tenant.notification_provider_missing': CANNOT_SEND,
  'platform-tenant.first_owner_invite_base_url_not_configured': CANNOT_SEND,
  'platform-tenant.first_owner_invite_base_url_invalid': CANNOT_SEND,
  'notification.delivery.failed': NOT_SENT,
  'notification.delivery.unavailable': NOT_SENT,
  // The try before is still at it, or somebody else was in the way: the same button is right again.
  'endpoint.idempotency_in_progress': UNCLEAR,
  'persistence.lock_timeout': UNCLEAR,
  'persistence.optimistic_lock_conflict': UNCLEAR,
};

/** Why an invitation has not been sent, sent again or taken back; `null` when nothing has failed. */
export function refusalText(failure: unknown): string | null {
  return failure === null ? null : failureText(failure, REFUSALS, UNCLEAR);
}

/** What the dialog says once the mail is on its way. */
export function sentTexts({ email, expiresAt }: MemberInvitationDto) {
  return {
    title: '邀请已经寄出',
    said: `邀请已经寄给 ${email}，里面的链接到 ${momentText(expiresAt)} 为止有效。`,
    next: '对方没有收到的话，请先看看垃圾邮件；还是没有，就在“还没接受的邀请”里重发。',
  };
}
