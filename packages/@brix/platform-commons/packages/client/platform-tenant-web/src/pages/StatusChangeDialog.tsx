/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file StatusChangeDialog — takes a member out of use, which keeps them out from their next step on, or puts them back
 * into use (multi-tenant §8.1).
 */

import { useStatusChange } from '../hooks/useTenantMembers';
import { ChangeDialog } from '../internal/change-dialog';
import { memberRefusal, nameOf } from '../internal/member-changes';
import { memberTypeLabel } from '../internal/member-labels';
import type { StatusChangeDto, TenantMemberDto } from '../types';

export interface StatusChangeDialogProps {
  readonly member: TenantMemberDto;
  readonly status: StatusChangeDto['status'];
  /** The server has answered, or has not: the list may have changed. */
  readonly onTried: () => void;
  readonly onClose: () => void;
}

export function StatusChangeDialog({ member, status, onTried, onClose }: StatusChangeDialogProps) {
  const { sending, failure, done, send } = useStatusChange();
  const who = nameOf(member);
  const texts = status === 'DISABLED' ? {
    title: '停用成员',
    effect: `${who}马上进不了这个租户，正在填、还没提交的内容会丢。已经做完的都留着，以后也可以恢复。`,
    confirm: '停用',
    danger: true,
    done: { title: '已经停用', said: `${who}已经停用，进不了这个租户了。` },
  } : {
    title: '恢复成员',
    effect: `${who}又能进这个租户，角色还是${memberTypeLabel(member.memberType)}。对方可能要重新登录。`,
    confirm: '恢复',
    done: { title: '已经恢复', said: `${who}已经恢复，可以进来了。` },
  };

  async function goOn(): Promise<void> {
    await send({ memberId: member.memberId, status });
    onTried();
  }

  return (
    <ChangeDialog
      {...texts}
      sending={sending}
      refusal={memberRefusal(failure, member)}
      done={done && texts.done}
      onConfirm={() => void goOn()}
      onClose={onClose}
    />
  );
}
