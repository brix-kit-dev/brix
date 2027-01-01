/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file InviteMemberDialog — invites somebody to the tenant (multi-tenant §5.5). A mail brings them the link; nobody
 * sees it here. The answer does not tell whether anybody has an account with the address.
 */

import { useState } from 'react';
import { useUI } from '@brix-sdk/runtime-sdk-react';
import { useInviteMember } from '../hooks/useMemberInvitations';
import { ChangeDialog } from '../internal/change-dialog';
import { refusalText, sentTexts } from '../internal/invitation-texts';
import { memberTypeLabel } from '../internal/member-labels';

/** The plain address, as the server takes it and a browser's own e-mail field, in a domain with a dot. */
const ADDRESS = new RegExp(
  "^[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*"
  + '@[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$');

/** What each role is for, from the one that may do least. */
const ROLES: Readonly<Record<string, string>> = {
  MEMBER: '能用日常功能；成员名单里只看得到自己。',
  ADMIN: '还能看到全部成员，邀请管理员和成员。',
  OWNER: '和您一样，什么都能做，包括邀请别的所有者。',
};

export interface InviteMemberDialogProps {
  /** Whether whoever is signed in may make somebody an owner. */
  readonly mayAppointOwners: boolean;
  /** The server has answered, or has not: the list may have changed. */
  readonly onTried: () => void;
  readonly onClose: () => void;
}

export function InviteMemberDialog({ mayAppointOwners, onTried, onClose }: InviteMemberDialogProps) {
  const { Input, Select } = useUI();
  const { sending, failure, done, send } = useInviteMember();
  const [email, setEmail] = useState('');
  const [role, setRole] = useState('MEMBER');
  const [tried, setTried] = useState(false);
  const address = email.trim();
  const wrong = !ADDRESS.test(address);
  const roles = Object.keys(ROLES).filter((one) => one !== 'OWNER' || mayAppointOwners);

  async function invite(): Promise<void> {
    setTried(true);
    if (wrong) return;
    await send({ email: address, role });
    onTried();
  }

  return (
    <ChangeDialog
      title="邀请同事"
      effect="系统会给对方寄一封邮件，照着里面的链接做就能加入。"
      confirm="寄出邀请"
      sending={sending}
      refusal={refusalText(failure)}
      done={done && sentTexts(done.answer)}
      onConfirm={() => void invite()}
      onClose={onClose}
    >
      <Input
        type="email"
        label="邮箱"
        value={email}
        onChange={(event) => setEmail(event.target.value)}
        error={tried && wrong}
        helperText={tried && wrong ? '请填完整的邮箱，比如 name@example.com。' : undefined}
        maxLength={128}
        disabled={sending}
        autoComplete="off"
        required
        fullWidth
      />
      <Select
        label="角色"
        options={roles.map((one) => ({ value: one, label: memberTypeLabel(one) }))}
        value={role}
        onChange={(one) => setRole(String(one))}
        helperText={ROLES[role]}
        disabled={sending}
        fullWidth
      />
    </ChangeDialog>
  );
}
