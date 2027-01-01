/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file Members of the tenant
 * @description Who belongs to the tenant, with their role and whether they are in use (multi-tenant §11.3). The server
 * names everybody to an owner or an administrator, and a plain member only to themselves.
 */

import { useUI } from '@brix-sdk/runtime-sdk-react';
import type { TableColumn } from '@brix-sdk/runtime-sdk-api-web';
import { useTenantMembers } from '../hooks/useTenantMembers';
import { failureText } from '../internal/failure-text';
import { memberStatusLabel, memberTypeLabel } from '../internal/member-labels';
import type { TenantMemberDto } from '../types';

export function TenantMemberPage() {
  const { Alert, Button, Card, Pagination, Skeleton, Stack, Table, Tag, Typography } = useUI();
  const { loading, render, goTo, refresh } = useTenantMembers();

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
  ];

  return (
    <Stack spacing={16} style={{ padding: 24, maxWidth: 1100 }}>
      <Stack direction="row" spacing={16} align="center" justify="space-between">
        <Typography variant="h5" component="h1">成员</Typography>
        <Button variant="secondary" loading={loading} disabled={loading} onClick={() => void refresh()}>刷新</Button>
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
    </Stack>
  );
}
