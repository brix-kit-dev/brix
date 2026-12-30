/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file PlatformMessagesPage — how far the messages between modules have come (super-admin BRX-SA-OWNER-006).
 *
 * Nothing can be changed here. The backend records each look in the platform audit, so the page looks when it is opened
 * and when somebody asks it to, and not by itself.
 */

import { useState, type FormEvent, type ReactNode } from 'react';
import { useI18n, useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { usePlatformMessages } from '../hooks/usePlatformMessages';
import { I18N_KEYS, I18N_NAMESPACE, makeT, type I18nTuple } from '../i18n';
import { lookFailureText } from '../internal/message-failure';
import { readTime, showTime, waited } from '../internal/message-time';
import {
  AdminPageShell,
  DataTable,
  PageHeader,
  StatusBadge,
  SummaryGrid,
  ToolbarPanel,
  TriState,
  useUIStrict,
  type StatusKind,
} from '../internal/ui-kit';
import type {
  PlatformMessageKind,
  PlatformMessageOverviewDto,
  PlatformMessageQuery,
  PlatformMessageStatus,
} from '../types';
import { PlatformMessageDialog } from './PlatformMessageDialog';

const TEXTS = I18N_KEYS.messages;

const STATUSES: Readonly<Record<PlatformMessageStatus, { text: I18nTuple; kind: StatusKind }>> = {
  WAITING: { text: TEXTS.statusWaiting, kind: 'info' },
  SENT: { text: TEXTS.statusSent, kind: 'success' },
  PARKED: { text: TEXTS.statusParked, kind: 'error' },
  DISCARDED: { text: TEXTS.statusDiscarded, kind: 'neutral' },
};

type Text = (entry: I18nTuple, vars?: Record<string, unknown>) => string;

export function PlatformMessagesPage(): JSX.Element {
  const { Button } = useUIStrict();
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const messages = usePlatformMessages();
  const [opened, setOpened] = useState<{ messageId: string; messageType: string } | null>(null);
  const shown = messages.error ? null : messages.data;
  const filtered = Object.keys(messages.query).length > 0;

  return (
    <AdminPageShell maxWidth={1240}>
      <PageHeader
        title={tt(TEXTS.title)}
        subtitle={tt(TEXTS.subtitle)}
        actions={
          <Button
            variant="secondary"
            onClick={() => void messages.refresh()}
            loading={messages.loading}
            disabled={messages.loading}
            data-testid="messages-refresh"
          >
            {tt(TEXTS.refresh)}
          </Button>
        }
      />

      {shown ? <Numbers overview={shown} tt={tt} /> : null}
      {shown && shown.stopped.length > 0 ? <Stopped overview={shown} tt={tt} onOpen={setOpened} /> : null}

      <SectionTitle>{tt(TEXTS.latest)}</SectionTitle>
      <Filters
        messageTypes={messages.data?.messageTypes ?? []}
        loading={messages.loading}
        onSearch={messages.search}
        tt={tt}
      />
      <TriState
        loading={messages.loading}
        error={messages.error}
        data={messages.data}
        isEmpty={(overview) => overview.messages.length === 0}
        loadingNode={tt(TEXTS.loading)}
        errorNode={(failure) => lookFailureText(failure, tt)}
        emptyNode={tt(shown?.unread.length ? TEXTS.noneRead : filtered ? TEXTS.noneFound : TEXTS.none)}
      >
        {(overview) => (
          <DataTable
            dense
            rowKey={(each) => each.messageId}
            rows={overview.messages}
            columns={[
              { key: 'time', header: tt(TEXTS.colTime), render: (each) => showTime(each.writtenAt) },
              {
                key: 'type',
                header: tt(TEXTS.colType),
                render: (each) => <MessageType kind={each.kind} type={each.messageType} tt={tt} />,
              },
              { key: 'publisher', header: tt(TEXTS.colPublisher), render: (each) => each.publisher },
              { key: 'tenant', header: tt(TEXTS.colTenant), render: (each) => each.tenantId ?? tt(TEXTS.platform) },
              {
                key: 'status',
                header: tt(TEXTS.colStatus),
                render: (each) => (
                  <StatusBadge kind={STATUSES[each.status].kind}>{tt(STATUSES[each.status].text)}</StatusBadge>
                ),
              },
              {
                key: 'id',
                header: tt(TEXTS.colId),
                render: (each) => <OpenMessage {...each} onOpen={setOpened} />,
              },
            ]}
          />
        )}
      </TriState>
      <Pages
        first={messages.query.olderThan === undefined}
        last={!shown?.older}
        loading={messages.loading}
        onLatest={() => messages.search({ ...messages.query, olderThan: undefined })}
        onOlder={messages.older}
        tt={tt}
      />
      <Note>{tt(TEXTS.notShown)}</Note>

      {opened ? (
        <PlatformMessageDialog key={opened.messageId} {...opened} onClose={() => setOpened(null)} />
      ) : null}
    </AdminPageShell>
  );
}

/** What waits and what has stopped, of all modules and by subscription. A number nobody knows now is not 0. */
function Numbers(props: { overview: PlatformMessageOverviewDto; tt: Text }): JSX.Element {
  const { Alert } = useUIStrict();
  const { overview, tt } = props;
  const { backlog } = overview;
  const number = (value: number | undefined): ReactNode => value ?? tt(TEXTS.notKnown);
  const atMost = (value: number | undefined): ReactNode => (value ? tt(TEXTS.atMost, { n: value }) : number(value));
  const stopped = (value: number | undefined) => ({
    value: number(value),
    helper: tt(TEXTS.stoppedHint),
    tone: value === undefined ? 'warning' as const : value > 0 ? 'error' as const : 'neutral' as const,
  });
  const oldest = backlog.waitingSince ? waited(backlog.waitingSince, overview.readAt) : null;

  return (
    <>
      <SummaryGrid
        items={[
          {
            label: tt(TEXTS.waiting),
            value: number(backlog.waiting),
            helper: oldest ? tt(TEXTS.waitingOldest, { time: tt(...oldest) }) : tt(TEXTS.waitingHint),
            tone: backlog.waiting === undefined ? 'warning' : 'brand',
          },
          {
            label: tt(TEXTS.unfinished),
            value: atMost(backlog.unfinished),
            helper: tt(TEXTS.unfinishedHint),
            tone: backlog.unfinished === undefined ? 'warning' : 'brand',
          },
          { label: tt(TEXTS.unsent), ...stopped(backlog.parkedInOutboxes) },
          { label: tt(TEXTS.unhandled), ...stopped(backlog.parkedAtSubscriptions) },
        ]}
      />
      {overview.unread.length > 0 ? (
        <Alert severity="warning" data-testid="messages-unread">
          {tt(TEXTS.unread, { modules: overview.unread.join(', ') })}
        </Alert>
      ) : null}
      <SectionTitle>{tt(TEXTS.subscriptions)}</SectionTitle>
      {overview.subscriptions.length === 0 ? <Note>{tt(TEXTS.noSubscriptions)}</Note> : (
        <DataTable
          dense
          rowKey={(each) => `${each.moduleId} ${each.kind} ${each.messageType}`}
          rows={overview.subscriptions}
          columns={[
            { key: 'module', header: tt(TEXTS.colTaker), render: (each) => each.moduleId },
            {
              key: 'takes',
              header: tt(TEXTS.colTakes),
              render: (each) => <MessageType kind={each.kind} type={each.messageType} tt={tt} />,
            },
            { key: 'unfinished', header: tt(TEXTS.unfinished), render: (each) => atMost(each.unfinished) },
            { key: 'parked', header: tt(TEXTS.unhandled), render: (each) => number(each.parked) },
          ]}
        />
      )}
    </>
  );
}

/** What waits for an operator, the longest first. A record that is no message has no number, and nothing to open. */
function Stopped(props: {
  overview: PlatformMessageOverviewDto; tt: Text; onOpen: (message: OpenedMessage) => void;
}): JSX.Element {
  const { overview, tt, onOpen } = props;
  const rows = overview.stopped.map((each, index) => ({ ...each, key: index }));
  return (
    <>
      <SectionTitle>{tt(TEXTS.stopped)}</SectionTitle>
      <DataTable
        dense
        rowKey={(each) => each.key}
        rows={rows}
        columns={[
          {
            key: 'place',
            header: tt(TEXTS.colPlace),
            render: (each) => tt(each.place === 'OUTBOX' ? TEXTS.placeOutbox : TEXTS.placeSubscription,
              { module: each.moduleId }),
          },
          { key: 'type', header: tt(TEXTS.colType), render: (each) => each.messageType ?? tt(TEXTS.unreadable) },
          {
            key: 'id',
            header: tt(TEXTS.colId),
            render: ({ messageId, messageType }) => (messageId && messageType
              ? <OpenMessage messageId={messageId} messageType={messageType} onOpen={onOpen} /> : '—'),
          },
          { key: 'reason', header: tt(TEXTS.colReason), render: (each) => each.reasonCode ?? '—' },
          { key: 'attempts', header: tt(TEXTS.colAttempts), render: (each) => each.attempts },
          { key: 'since', header: tt(TEXTS.colSince), render: (each) => showTime(each.since) },
        ]}
      />
      <Note>{tt(TEXTS.stoppedHelp)}</Note>
    </>
  );
}

/** Which messages the list holds. What is typed counts once it is asked for: each look is a record in the audit log. */
function Filters(props: {
  messageTypes: readonly string[]; loading: boolean; onSearch: (query: PlatformMessageQuery) => void; tt: Text;
}): JSX.Element {
  const { Button, Input, Select } = useUIStrict();
  const { tt } = props;
  const [messageType, setMessageType] = useState('');
  const [status, setStatus] = useState('');
  const [messageId, setMessageId] = useState('');
  const [before, setBefore] = useState('');
  const writtenBefore = before.trim() ? readTime(before) : undefined;
  const any = { value: '', label: tt(TEXTS.any) };

  function find(event: FormEvent): void {
    event.preventDefault();
    if (props.loading || writtenBefore === null) return;
    props.onSearch({
      ...(messageType ? { messageType } : {}),
      ...(status ? { status: status as PlatformMessageStatus } : {}),
      ...(messageId.trim() ? { messageId: messageId.trim() } : {}),
      ...(writtenBefore ? { writtenBefore } : {}),
    });
  }

  return (
    <form onSubmit={find}>
      <ToolbarPanel>
        <div style={{ minWidth: 240 }}>
          <Select
            label={tt(TEXTS.colType)}
            options={[any, ...props.messageTypes.map((each) => ({ value: each, label: each }))]}
            value={messageType}
            onChange={(value) => setMessageType((value as string) ?? '')}
            fullWidth
            data-testid="messages-filter-type"
          />
        </div>
        <div style={{ minWidth: 160 }}>
          <Select
            label={tt(TEXTS.colStatus)}
            options={[any, ...Object.entries(STATUSES).map(([value, { text }]) => ({ value, label: tt(text) }))]}
            value={status}
            onChange={(value) => setStatus((value as string) ?? '')}
            fullWidth
            data-testid="messages-filter-status"
          />
        </div>
        <div style={{ minWidth: 300 }}>
          <Input
            label={tt(TEXTS.colId)}
            value={messageId}
            onChange={(event) => setMessageId(event.target.value)}
            maxLength={64}
            fullWidth
            data-testid="messages-filter-id"
          />
        </div>
        <div style={{ minWidth: 200 }}>
          <Input
            label={tt(TEXTS.before)}
            value={before}
            onChange={(event) => setBefore(event.target.value)}
            placeholder="2026-12-30 19:26"
            error={writtenBefore === null}
            helperText={writtenBefore === null ? tt(TEXTS.beforeHint) : undefined}
            fullWidth
            data-testid="messages-filter-before"
          />
        </div>
        <Button type="submit" disabled={props.loading || writtenBefore === null} data-testid="messages-find">
          {tt(TEXTS.find)}
        </Button>
      </ToolbarPanel>
    </form>
  );
}

function Pages(props: {
  first: boolean; last: boolean; loading: boolean; onLatest: () => void; onOlder: () => void; tt: Text;
}): JSX.Element | null {
  const { Button } = useUIStrict();
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  if (props.first && props.last) {
    return null;
  }
  return (
    <div style={{ display: 'flex', gap: t.space.sm, justifyContent: 'flex-end', marginTop: t.space.sm }}>
      {props.first ? null : (
        <Button variant="secondary" onClick={props.onLatest} disabled={props.loading} data-testid="messages-latest">
          {props.tt(TEXTS.latestAgain)}
        </Button>
      )}
      {props.last ? null : (
        <Button variant="secondary" onClick={props.onOlder} disabled={props.loading} data-testid="messages-older">
          {props.tt(TEXTS.older)}
        </Button>
      )}
    </div>
  );
}

function MessageType(props: { kind: PlatformMessageKind; type: string; tt: Text }): JSX.Element {
  return (
    <span>
      {props.type}
      {props.kind === 'COMMAND' ? <> <StatusBadge kind="neutral">{props.tt(TEXTS.command)}</StatusBadge></> : null}
    </span>
  );
}

interface OpenedMessage {
  messageId: string;
  messageType: string;
}

function OpenMessage(props: OpenedMessage & { onOpen: (message: OpenedMessage) => void }): JSX.Element {
  const { Button } = useUIStrict();
  const { messageId, messageType, onOpen } = props;
  return (
    <Button
      variant="text"
      size="small"
      onClick={() => onOpen({ messageId, messageType })}
      style={{ padding: 0, fontFamily: 'monospace', textTransform: 'none', overflowWrap: 'anywhere' }}
      data-testid="messages-open"
    >
      {messageId}
    </Button>
  );
}

function SectionTitle(props: { children: ReactNode }): JSX.Element {
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  return (
    <h2
      style={{
        margin: `${t.space.lg} 0 ${t.space.sm}`,
        color: t.colors.text.primary,
        fontSize: t.typography.titleSmall.fontSize,
        fontWeight: 700,
        lineHeight: t.typography.titleSmall.lineHeight,
      }}
    >
      {props.children}
    </h2>
  );
}

function Note(props: { children: ReactNode }): JSX.Element {
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  return (
    <p
      style={{
        margin: `${t.space.sm} 0 0`,
        color: t.colors.text.secondary,
        fontSize: t.typography.bodySmall.fontSize,
        lineHeight: t.typography.bodySmall.lineHeight,
      }}
    >
      {props.children}
    </p>
  );
}
