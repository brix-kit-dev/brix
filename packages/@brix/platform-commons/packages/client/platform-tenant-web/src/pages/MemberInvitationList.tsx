/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file MemberInvitationList — the invitations of the tenant that nobody has accepted yet, below its members. */

import { useUI } from '@brix-sdk/runtime-sdk-react';
import type { TableColumn } from '@brix-sdk/runtime-sdk-api-web';
import type { PagedList } from '../hooks/usePagedList';
import { failureText } from '../internal/failure-text';
import { invitationStatusLabel, memberTypeLabel, momentText } from '../internal/member-labels';
import type { MemberInvitationDto, PageDto } from '../types';

export interface MemberInvitationListProps {
  readonly invitations: PagedList<PageDto<MemberInvitationDto>>;
  /** Whether whoever is signed in may touch the invitation of an owner. */
  readonly mayAppointOwners: boolean;
  readonly onChange: (change: 'resend' | 'revoke', invitation: MemberInvitationDto) => void;
}

/** Shows nothing when nobody is waited for. */
export function MemberInvitationList({ invitations, mayAppointOwners, onChange }: MemberInvitationListProps) {
  const { Alert, Button, Card, Pagination, Stack, Table, Tag, Typography } = useUI();
  const { loading, render, goTo, refresh } = invitations;

  const columns: TableColumn<MemberInvitationDto>[] = [
    {
      key: 'email',
      title: '邮箱',
      render: (_, { email }) => (
        <span style={{ display: 'inline-block', minWidth: 160, overflowWrap: 'anywhere' }}>{email}</span>
      ),
    },
    {
      key: 'role',
      title: '角色',
      render: (_, { role }) => <span style={{ whiteSpace: 'nowrap' }}>{memberTypeLabel(role)}</span>,
    },
    {
      key: 'status',
      title: '状态',
      render: (_, { status }) => {
        const { label, color } = invitationStatusLabel(status);
        return <Tag size="small" color={color}>{label}</Tag>;
      },
    },
    { key: 'expiresAt', title: '链接有效到', render: (_, { expiresAt }) => momentText(expiresAt) },
    {
      key: 'changes',
      title: '操作',
      render: (_, invitation) => (invitation.role === 'OWNER' && !mayAppointOwners ? '所有者才能改' : (
        <span style={{ whiteSpace: 'nowrap' }}>
          <Button variant="text" size="small" onClick={() => onChange('resend', invitation)}>重发</Button>
          <Button variant="text" size="small" onClick={() => onChange('revoke', invitation)}>撤销</Button>
        </span>
      )),
    },
  ];

  return render((open) => (open.total === 0 ? null : (
    <Stack spacing={16}>
      <Typography variant="h6" component="h2">还没接受的邀请</Typography>
      <Card>
        <Table
          columns={columns as TableColumn[]}
          dataSource={[...open.items]}
          rowKey={'invitationId' as never}
          loading={loading}
          emptyText="这一页没有邀请。"
        />
      </Card>
      {open.total > open.size ? (
        <Pagination current={open.page} total={open.total} pageSize={open.size} onChange={goTo} />
      ) : null}
    </Stack>
  )), {
    loading: null,
    isEmpty: () => false,
    error: (failure) => (
      <Alert severity="error">
        看不到还没接受的邀请。{failureText(failure)}
        <Button variant="text" size="small" onClick={() => void refresh()}>再试一次</Button>
      </Alert>
    ),
  });
}
