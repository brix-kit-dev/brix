/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file InvitationChangeDialog — sends an invitation again, or takes it back (multi-tenant §5.7). */

import { useInvitationChange } from '../hooks/useMemberInvitations';
import { ChangeDialog } from '../internal/change-dialog';
import { invitationRefusal, sentTexts } from '../internal/invitation-texts';
import type { MemberInvitationDto } from '../types';

export interface InvitationChangeDialogProps {
  readonly change: 'resend' | 'revoke';
  readonly invitation: MemberInvitationDto;
  /** The server has answered, or has not: the list may have changed. */
  readonly onTried: () => void;
  readonly onClose: () => void;
}

export function InvitationChangeDialog({ change, invitation, onTried, onClose }: InvitationChangeDialogProps) {
  const { sending, failure, done, send } = useInvitationChange(change);
  const { email, invitationId } = invitation;
  const texts = change === 'resend' ? {
    title: '重发邀请',
    effect: `会给 ${email} 寄一封新邮件，以前寄的链接马上作废。`,
    confirm: '重发',
  } : {
    title: '撤销邀请',
    effect: `寄给 ${email} 的链接马上作废。以后要请对方加入，得重新邀请。`,
    confirm: '撤销邀请',
    danger: true,
  };

  async function goOn(): Promise<void> {
    await send(invitationId);
    onTried();
  }

  return (
    <ChangeDialog
      {...texts}
      sending={sending}
      refusal={invitationRefusal(failure)}
      done={done && (done.answer ? sentTexts(done.answer) : { title: '邀请已经撤销', said: `给 ${email} 的邀请已经撤销。` })}
      onConfirm={() => void goOn()}
      onClose={onClose}
    />
  );
}
