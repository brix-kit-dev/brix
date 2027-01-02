/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file RoleChangeDialog — gives a member another role, which counts from their next step on (multi-tenant §8.2). */

import { useState } from 'react';
import { useUI } from '@brix-sdk/runtime-sdk-react';
import { useRoleChange } from '../hooks/useTenantMembers';
import { ChangeDialog } from '../internal/change-dialog';
import { memberRefusal, nameOf } from '../internal/member-changes';
import { ROLES, memberTypeLabel } from '../internal/member-labels';
import type { TenantMemberDto } from '../types';

/** What somebody hears before they give their own role away. */
const ONES_OWN: Readonly<Record<string, string>> = {
  OWNER: '这是您自己的角色。改了以后您就不是所有者了，也不能自己改回来，要请别的所有者帮忙。',
  ADMIN: '这是您自己的角色。改成成员以后，您看不到别人，也不能自己改回来，要请所有者或别的管理员帮忙。',
};

export interface RoleChangeDialogProps {
  readonly member: TenantMemberDto;
  /** Whether whoever is signed in may make somebody an owner. */
  readonly mayAppointOwners: boolean;
  /** The server has answered, or has not: the list may have changed. */
  readonly onTried: () => void;
  readonly onClose: () => void;
}

export function RoleChangeDialog({ member, mayAppointOwners, onTried, onClose }: RoleChangeDialogProps) {
  const { Select } = useUI();
  const { sending, failure, done, send } = useRoleChange();
  const [role, setRole] = useState(member.memberType === 'ADMIN' ? 'MEMBER' : 'ADMIN');
  const given = Object.keys(ROLES).filter((one) => one !== 'OWNER' || mayAppointOwners);
  const who = nameOf(member);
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
        ? ONES_OWN[member.memberType] ?? ''
        : `${who}现在是${memberTypeLabel(member.memberType)}。改了马上生效，对方不用重新登录。`}
      confirm="改角色"
      sending={sending}
      refusal={memberRefusal(failure, member)}
      done={done && { title: '角色已经改了', said: `${who}现在是${memberTypeLabel(role)}。` }}
      onConfirm={() => void change()}
      onClose={onClose}
    >
      <Select
        label="新角色"
        options={given.map((one) => ({ value: one, label: memberTypeLabel(one) }))}
        value={role}
        onChange={(one) => setRole(String(one))}
        helperText={same ? `${who}现在就是${memberTypeLabel(role)}，请选另一个。` : ROLES[role]}
        disabled={sending}
        fullWidth
      />
    </ChangeDialog>
  );
}
