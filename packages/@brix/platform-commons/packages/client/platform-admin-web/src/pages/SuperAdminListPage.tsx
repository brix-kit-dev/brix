/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file SuperAdminListPage — who administers the platform, and what one of them does to another (super-admin §8.2, §9).
 *
 * What it offers follows the permissions and the state of each one, so that nobody presses what would come to nothing;
 * the server decides.
 */

import { useState } from 'react';
import { useAuth, useI18n, useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_ADMIN_PERMISSIONS, PLATFORM_ADMIN_STATUS } from '../constants';
import { useSuperAdminList } from '../hooks/useSuperAdminList';
import { I18N_KEYS, I18N_NAMESPACE, makeT, type I18nTuple } from '../i18n';
import { failureText } from '../internal/failure-text';
import { showTime } from '../internal/message-time';
import {
  AdminPageShell,
  DataTable,
  PageHeader,
  StatusBadge,
  TriState,
  useUIStrict,
  type StatusKind,
} from '../internal/ui-kit';
import type { PlatformAdminDto } from '../types';
import { CreateSuperAdminDialog } from './CreateSuperAdminDialog';
import { ResetPasswordDialog } from './ResetPasswordDialog';
import { RevokeSuperAdminDialog } from './RevokeSuperAdminDialog';

const TEXTS = I18N_KEYS.admins;

type State = 'ready' | 'setup' | 'closed' | 'revoked';

const STATES: Readonly<Record<State, { text: I18nTuple; kind: StatusKind }>> = {
  ready: { text: TEXTS.stateReady, kind: 'success' },
  setup: { text: TEXTS.stateSetup, kind: 'info' },
  closed: { text: TEXTS.stateClosed, kind: 'error' },
  revoked: { text: TEXTS.stateRevoked, kind: 'neutral' },
};

type Opened = { what: 'add' } | { what: 'reset' | 'revoke'; admin: PlatformAdminDto };

export function SuperAdminListPage(): JSX.Element {
  const { Alert, Button, message } = useUIStrict();
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const { user, hasPermission } = useAuth();
  const list = useSuperAdminList();
  const [opened, setOpened] = useState<Opened | null>(null);
  const admins = [...(list.data?.content ?? [])].sort(presentFirst);
  const known = list.data !== null && !list.error;
  const mayReset = hasPermission(PLATFORM_ADMIN_PERMISSIONS.ADMIN_RESET_PASSWORD);
  const mayRevoke = hasPermission(PLATFORM_ADMIN_PERMISSIONS.ADMIN_REVOKE);

  const readAgain = (): void => void list.refresh();
  // What somebody has just tried may have been done, or refused because the list was an old one.
  const close = (): void => {
    setOpened(null);
    readAgain();
  };

  function actionsOf(admin: PlatformAdminDto): JSX.Element | null {
    const state = stateOf(admin);
    if (admin.identityId === user?.id || state === 'revoked') {
      return null;
    }
    return (
      <div style={{ display: 'flex', gap: t.space.xs }}>
        {mayReset && state !== 'closed' ? (
          <Button
            size="small"
            variant="secondary"
            onClick={() => setOpened({ what: 'reset', admin })}
            data-testid="super-admin-row-reset"
          >
            {tt(TEXTS.reset)}
          </Button>
        ) : null}
        {mayRevoke ? (
          <Button
            size="small"
            variant="secondary"
            onClick={() => setOpened({ what: 'revoke', admin })}
            data-testid="super-admin-row-revoke"
          >
            {tt(TEXTS.revoke)}
          </Button>
        ) : null}
      </div>
    );
  }

  return (
    <AdminPageShell maxWidth={1240}>
      <PageHeader
        title={tt(TEXTS.title)}
        subtitle={tt(TEXTS.subtitle)}
        actions={
          <>
            {hasPermission(PLATFORM_ADMIN_PERMISSIONS.ADMIN_CREATE) ? (
              <Button onClick={() => setOpened({ what: 'add' })} data-testid="super-admin-add">{tt(TEXTS.add)}</Button>
            ) : null}
            <Button
              variant="secondary"
              onClick={readAgain}
              loading={list.loading}
              data-testid="super-admin-refresh"
            >
              {tt(TEXTS.refresh)}
            </Button>
          </>
        }
      />

      {known && admins.filter((each) => stateOf(each) === 'ready').length < 2 ? (
        <Alert severity="warning" style={{ marginBottom: t.space.md }} data-testid="super-admin-only-one">
          {tt(TEXTS.onlyOne)}
        </Alert>
      ) : null}
      <TriState
        loading={list.loading}
        error={list.error}
        data={list.data}
        isEmpty={(page) => page.content.length === 0}
        loadingNode={tt(TEXTS.loading)}
        errorNode={(failure) => failureText(failure, tt)}
        emptyNode={tt(TEXTS.none)}
      >
        {(page) => (
          <>
            <DataTable
              rowKey={(each) => each.adminId}
              rows={admins}
              columns={[
                {
                  key: 'name',
                  header: tt(TEXTS.colName),
                  render: (each) => (
                    <div style={{ display: 'grid', gap: t.space.xs, overflowWrap: 'anywhere' }}>
                      <strong>{each.identityId === user?.id ? tt(TEXTS.own, { name: each.username }) : each.username}</strong>
                      <span style={{ color: t.colors.text.secondary }}>{each.email}</span>
                      {each.notes ? <span style={{ color: t.colors.text.secondary }}>{each.notes}</span> : null}
                    </div>
                  ),
                },
                {
                  key: 'state',
                  header: tt(TEXTS.colState),
                  render: (each) => {
                    const { text, kind } = STATES[stateOf(each)];
                    return <StatusBadge kind={kind}>{tt(text)}</StatusBadge>;
                  },
                },
                {
                  key: 'lastLogin',
                  header: tt(TEXTS.colLastLogin),
                  render: (each) => (each.lastLoginAt ? showTime(each.lastLoginAt) : tt(TEXTS.never)),
                },
                {
                  key: 'added',
                  header: tt(TEXTS.colAdded),
                  render: (each) => (each.createdAt ? showTime(each.createdAt) : '—'),
                },
                { key: 'actions', header: tt(TEXTS.colActions), render: actionsOf },
              ]}
            />
            {page.totalElements > admins.length ? (
              <p style={{ color: t.colors.text.secondary }}>
                {tt(TEXTS.shownOf, { shown: admins.length, all: page.totalElements })}
              </p>
            ) : null}
          </>
        )}
      </TriState>

      {opened?.what === 'add' ? <CreateSuperAdminDialog onClose={close} /> : null}
      {opened?.what === 'reset' ? <ResetPasswordDialog admin={opened.admin} onClose={close} /> : null}
      {opened?.what === 'revoke' ? (
        <RevokeSuperAdminDialog
          admin={opened.admin}
          onClose={close}
          onDone={() => {
            close();
            message.success(tt(TEXTS.revoked, { name: opened.admin.username }));
          }}
        />
      ) : null}
    </AdminPageShell>
  );
}

/** Whether they can sign in. An operator may close the account of somebody who is an administrator all the same. */
function stateOf(admin: PlatformAdminDto): State {
  if (admin.status !== PLATFORM_ADMIN_STATUS.ACTIVE) {
    return 'revoked';
  }
  if (admin.identityStatus === 'LOCKED' || admin.identityStatus === 'DISABLED') {
    return 'closed';
  }
  return admin.mfaEnabled ? 'ready' : 'setup';
}

/** Those who are administrators now, then those who were; of each, the one added last on top. */
function presentFirst(one: PlatformAdminDto, other: PlatformAdminDto): number {
  const past = (admin: PlatformAdminDto): number => (admin.status === PLATFORM_ADMIN_STATUS.ACTIVE ? 0 : 1);
  const added = (admin: PlatformAdminDto): number => Date.parse(admin.createdAt ?? '') || 0;
  return past(one) - past(other) || added(other) - added(one);
}
