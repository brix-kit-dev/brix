/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file RoleChangeDialog — gives a member another role, which counts from their next step on (multi-tenant §8.2). */

import { useState } from 'react';
import { useUI } from '@brix-sdk/runtime-sdk-react';
import { useRoleChange } from '../hooks/useTenantMembers';
import { ChangeDialog } from '../internal/change-dialog';
import { refusalText } from '../internal/failure-text';
import { ROLES, memberTypeLabel } from '../internal/member-labels';
import type { TenantMemberDto } from '../types';

const REFUSALS: Readonly<Record<string, string>> = {
  'platform-tenant.owner_only': '对方现在是所有者，这里改不了所有者的角色。请关上这个窗口，刷新名单。',
  'platform-tenant.member_not_found': '找不到这位成员了。请关上这个窗口，刷新名单。',
};

/** What somebody hears who changes their own role: the try before may have done it, and its answer got lost. */
const REFUSALS_OF_ONESELF: Readonly<Record<string, string>> = {
  ...REFUSALS,
  'endpoint.permission_denied': '您的角色可能已经改了。请关上这个窗口，看看名单。',
};

const GIVEN = ['MEMBER', 'ADMIN'];

export interface RoleChangeDialogProps {
  readonly member: TenantMemberDto;
  /** The server has answered, or has not: the list may have changed. */
  readonly onTried: () => void;
  readonly onClose: () => void;
}

export function RoleChangeDialog({ member, onTried, onClose }: RoleChangeDialogProps) {
  const { Select } = useUI();
  const { sending, failure, done, send } = useRoleChange();
  const [role, setRole] = useState(GIVEN.find((one) => one !== member.memberType) ?? 'MEMBER');
  const who = member.self ? '您' : member.email ? `${member.email} ` : '这位成员';
  // After a try nobody knows here which role they have: the server does, and it changes nothing when it is this one.
  const same = failure === null && role === member.memberType;

  async function change(): Promise<void> {
    if (same) return;
    await send({ memberId: member.memberId, role });
    onTried();
  }

  return (
    <ChangeDialog
      title="改角色"
      effect={member.self
        ? '这是您自己的角色。改成成员以后，您看不到别人，也不能自己改回来，要请所有者或别的管理员帮忙。'
        : `${who}现在是${memberTypeLabel(member.memberType)}。改了马上生效，对方不用重新登录。`}
      confirm="改角色"
      sending={sending}
      refusal={refusalText(failure, member.self ? REFUSALS_OF_ONESELF : REFUSALS)}
      done={done && { title: '角色已经改了', said: `${who}现在是${memberTypeLabel(role)}。` }}
      onConfirm={() => void change()}
      onClose={onClose}
    >
      <Select
        label="新角色"
        options={GIVEN.map((one) => ({ value: one, label: memberTypeLabel(one) }))}
        value={role}
        onChange={(one) => setRole(String(one))}
        helperText={same ? `${who}现在就是${memberTypeLabel(role)}，请选另一个。` : ROLES[role]}
        disabled={sending}
        fullWidth
      />
    </ChangeDialog>
  );
}
