/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file Members of the tenant
 * @description Who belongs to the tenant, with their role and whether they are in use, and who has been invited to it
 * (multi-tenant §11.3). The server names everybody to an owner or an administrator, and a plain member only to
 * themselves. What somebody may not do is not offered to them, and the server refuses it whatever this page shows.
 */

import { useState } from 'react';
import { useAuth, useUI } from '@brix-sdk/runtime-sdk-react';
import type { TableColumn } from '@brix-sdk/runtime-sdk-api-web';
import { useMemberInvitations } from '../hooks/useMemberInvitations';
import { useTenantMembers } from '../hooks/useTenantMembers';
import { failureText } from '../internal/failure-text';
import { memberStatusLabel, memberTypeLabel } from '../internal/member-labels';
import type { MemberInvitationDto, TenantMemberDto } from '../types';
import { InvitationChangeDialog } from './InvitationChangeDialog';
import { InviteMemberDialog } from './InviteMemberDialog';
import { MemberInvitationList } from './MemberInvitationList';
import { RoleChangeDialog } from './RoleChangeDialog';
import { StatusChangeDialog } from './StatusChangeDialog';

/** The dialog that is open. */
type Doing =
  | { readonly change: 'invite' }
  | { readonly change: 'resend' | 'revoke'; readonly invitation: MemberInvitationDto }
  | { readonly change: 'role'; readonly member: TenantMemberDto }
  | { readonly change: 'status'; readonly member: TenantMemberDto; readonly status: 'ACTIVE' | 'DISABLED' };

/** What somebody in use can become, and somebody out of use. Whoever has another status stays as they are. */
const OTHER_STATUS: Readonly<Record<string, { readonly status: 'ACTIVE' | 'DISABLED'; readonly label: string }>> = {
  ACTIVE: { status: 'DISABLED', label: '停用' },
  DISABLED: { status: 'ACTIVE', label: '恢复' },
};

export function TenantMemberPage() {
  const { Alert, Button, Card, Pagination, Skeleton, Stack, Table, Tag, Typography } = useUI();
  const { hasPermission } = useAuth();
  const mayInvite = hasPermission('tenant:member:invite');
  const mayAppointOwners = hasPermission('tenant:owner:transfer');
  const mayChangeRoles = hasPermission('tenant:member:update-role');
  const mayDisable = hasPermission('tenant:member:disable');
  const { loading, render, goTo, refresh } = useTenantMembers();
  const invitations = useMemberInvitations(mayInvite);
  const [doing, setDoing] = useState<Doing | null>(null);

  function refreshBoth(): void {
    void refresh();
    void invitations.refresh();
  }

  const columns: TableColumn<TenantMemberDto>[] = [
    {
      key: 'email',
      title: '邮箱',
      render: (_, member) => (
        <span style={{ display: 'inline-block', minWidth: 160, overflowWrap: 'anywhere' }}>
          {member.email ?? '账号已经不在了'}{member.self ? <> <Tag size="small" color="primary">您</Tag></> : null}
        </span>
      ),
    },
    {
      key: 'memberType',
      title: '角色',
      render: (_, member) => <span style={{ whiteSpace: 'nowrap' }}>{memberTypeLabel(member.memberType)}</span>,
    },
    {
      key: 'status',
      title: '状态',
      render: (_, member) => {
        const { label, color } = memberStatusLabel(member.status);
        return <Tag size="small" color={color}>{label}</Tag>;
      },
    },
    {
      key: 'joinedAt',
      title: '加入日期',
      render: (_, member) => new Date(member.joinedAt).toLocaleDateString('zh-CN'),
    },
    ...(mayChangeRoles || mayDisable ? [{
      key: 'changes',
      title: '操作',
      render: (_: unknown, member: TenantMemberDto) => {
        // Whoever is signed in can step down, but not lock themselves out.
        const other = mayDisable && !member.self ? OTHER_STATUS[member.status] : undefined;
        return member.memberType === 'OWNER' && !mayAppointOwners ? null : (
          <span style={{ whiteSpace: 'nowrap' }}>
            {mayChangeRoles ? (
              <Button variant="text" size="small" onClick={() => setDoing({ change: 'role', member })}>改角色</Button>
            ) : null}
            {other ? (
              <Button
                variant="text"
                size="small"
                onClick={() => setDoing({ change: 'status', member, status: other.status })}
              >
                {other.label}
              </Button>
            ) : null}
          </span>
        );
      },
    }] : []),
  ];

  return (
    <Stack spacing={16} style={{ padding: 24, maxWidth: 1100 }}>
      <Stack direction="row" spacing={16} align="center" justify="space-between">
        <Typography variant="h5" component="h1">成员</Typography>
        <Stack direction="row" spacing={8}>
          <Button variant="secondary" loading={loading} disabled={loading} onClick={refreshBoth}>刷新</Button>
          {mayInvite ? <Button onClick={() => setDoing({ change: 'invite' })}>邀请同事</Button> : null}
        </Stack>
      </Stack>
      {render((members) => (
        <Stack spacing={16}>
          <Typography variant="body2" color="textSecondary">
            {members.scope === 'TENANT'
              ? `共 ${members.total} 人`
              : '这里只列出您自己。要看其他成员，请找租户的所有者或管理员。'}
          </Typography>
          <Card>
            <Table
              columns={columns as TableColumn[]}
              dataSource={[...members.items]}
              rowKey={'memberId' as never}
              loading={loading}
              emptyText="这一页没有人。"
            />
          </Card>
          {members.total > members.size ? (
            <Pagination current={members.page} total={members.total} pageSize={members.size} onChange={goTo} />
          ) : null}
        </Stack>
      ), {
        loading: <Skeleton variant="paragraph" rows={4} />,
        isEmpty: () => false,
        error: (failure) => (
          <Alert severity="error">
            看不到成员名单。{failureText(failure)}
            <Button variant="text" size="small" onClick={() => void refresh()}>再试一次</Button>
          </Alert>
        ),
      })}
      {mayInvite ? (
        <MemberInvitationList
          invitations={invitations}
          mayAppointOwners={mayAppointOwners}
          onChange={(change, invitation) => setDoing({ change, invitation })}
        />
      ) : null}
      {doing?.change === 'invite' ? (
        <InviteMemberDialog
          mayAppointOwners={mayAppointOwners}
          onTried={() => void invitations.refresh()}
          onClose={() => setDoing(null)}
        />
      ) : null}
      {doing?.change === 'role' ? (
        <RoleChangeDialog
          member={doing.member}
          mayAppointOwners={mayAppointOwners}
          onTried={() => void refresh()}
          onClose={() => setDoing(null)}
        />
      ) : null}
      {doing?.change === 'status' ? (
        <StatusChangeDialog
          member={doing.member}
          status={doing.status}
          onTried={() => void refresh()}
          onClose={() => setDoing(null)}
        />
      ) : null}
      {doing?.change === 'resend' || doing?.change === 'revoke' ? (
        <InvitationChangeDialog
          {...doing}
          onTried={() => void invitations.refresh()}
          onClose={() => setDoing(null)}
        />
      ) : null}
    </Stack>
  );
}
