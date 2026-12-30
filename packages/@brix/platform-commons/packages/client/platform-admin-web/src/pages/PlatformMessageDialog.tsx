/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { ReactNode } from 'react';
import { useAuth, useI18n, useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_ADMIN_PERMISSIONS } from '../constants';
import { usePlatformMessage } from '../hooks/usePlatformMessages';
import { I18N_KEYS, I18N_NAMESPACE, makeT, type I18nTuple } from '../i18n';
import { lookFailureText } from '../internal/message-failure';
import { showTime } from '../internal/message-time';
import { TriState, useUIStrict, type StatusKind } from '../internal/ui-kit';
import type {
  PlatformMessageDto,
  PlatformMessagePayloadDto,
  PlatformMessageStatus,
  PlatformMessageWayDto,
} from '../types';

const TEXTS = I18N_KEYS.messages;

type Text = (entry: I18nTuple, vars?: Record<string, unknown>) => string;
type Taker = PlatformMessageWayDto['subscribers'][number];

export interface PlatformMessageDialogProps {
  messageId: string;
  messageType: string;
  onClose: () => void;
}

/** One message: where it has been, and what it says, for whoever may see that (super-admin BRX-SA-OWNER-006). */
export function PlatformMessageDialog(props: PlatformMessageDialogProps): JSX.Element {
  const { Modal } = useUIStrict();
  const { hasPermission } = useAuth();
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const one = usePlatformMessage(props.messageId);

  return (
    <Modal
      open
      title={props.messageType}
      size="large"
      onClose={props.onClose}
      onConfirm={props.onClose}
      confirmText={tt(TEXTS.close)}
      showCancel={false}
      data-testid="platform-message-dialog"
    >
      <div
        style={{
          color: t.colors.text.secondary, fontFamily: 'monospace', overflowWrap: 'anywhere', marginBottom: t.space.sm,
        }}
      >
        {props.messageId}
      </div>
      <TriState
        loading={one.loading}
        error={one.error}
        data={one.way}
        loadingNode={tt(TEXTS.loading)}
        errorNode={(failure) => lookFailureText(failure, tt)}
      >
        {(way) => (
          <>
            <Way way={way} tt={tt} />
            {hasPermission(PLATFORM_ADMIN_PERMISSIONS.MESSAGE_READ_PAYLOAD) ? (
              <Content
                payload={one.payload}
                loading={one.payloadLoading}
                error={one.payloadError}
                onShow={() => void one.showPayload()}
                tt={tt}
              />
            ) : null}
          </>
        )}
      </TriState>
    </Modal>
  );
}

/** From the outbox through Kafka to each module that takes it. */
function Way(props: { way: PlatformMessageWayDto; tt: Text }): JSX.Element {
  const { way: { message, subscribers }, tt } = props;
  return (
    <ol style={{ listStyle: 'none', margin: 0, padding: 0 }}>
      <Step kind="success" title={tt(TEXTS.stepWritten)}>
        {tt(TEXTS.writtenBy, { time: showTime(message.writtenAt), module: message.publisher })}
      </Step>
      <Step kind={SENT[message.status]} title={tt(TEXTS.stepKafka)}>{sentText(message, tt)}</Step>
      {subscribers.length === 0 ? <Step kind="neutral" title={tt(TEXTS.noTaker)} /> : null}
      {subscribers.map((each) => (
        <Step key={each.moduleId} kind={HANDLED[each.handling].kind} title={tt(TEXTS.stepHandled, { module: each.moduleId })}>
          {tt(HANDLED[each.handling].text, handledWith(each, tt))}
        </Step>
      ))}
      {message.traceId ? (
        <Step kind="neutral" title={tt(TEXTS.trace)}>
          <code style={{ overflowWrap: 'anywhere' }}>{message.traceId}</code>
          <div>{tt(TEXTS.traceHint)}</div>
        </Step>
      ) : null}
    </ol>
  );
}

const SENT: Readonly<Record<PlatformMessageStatus, StatusKind>> = {
  WAITING: 'info',
  SENT: 'success',
  PARKED: 'error',
  DISCARDED: 'neutral',
};

function sentText(message: PlatformMessageDto, tt: Text): string {
  const { status, attempts, sentAt, stoppedAt, reasonCode } = message;
  const reason = reasonText(reasonCode, tt);
  if (status === 'SENT') {
    return sentAt ? showTime(sentAt) : '—';
  }
  if (status === 'WAITING') {
    if (reasonCode === 'REPUBLISHED') {
      return tt(TEXTS.notSentYetAgain);
    }
    return reasonCode ? tt(TEXTS.notSentYetAfter, { n: attempts, reason }) : tt(TEXTS.notSentYet);
  }
  const time = stoppedAt ? showTime(stoppedAt) : '—';
  return status === 'PARKED' ? tt(TEXTS.notSent, { time, reason, n: attempts }) : tt(TEXTS.given, { time });
}

const HANDLED: Readonly<Record<Taker['handling'], { text: I18nTuple; kind: StatusKind }>> = {
  RECORDED: { text: TEXTS.handledRecorded, kind: 'success' },
  SUCCEEDED: { text: TEXTS.handledSucceeded, kind: 'success' },
  DUPLICATE: { text: TEXTS.handledDuplicate, kind: 'neutral' },
  CONFLICT: { text: TEXTS.handledConflict, kind: 'warning' },
  REJECTED: { text: TEXTS.handledRejected, kind: 'warning' },
  DISCARDED: { text: TEXTS.handledDiscarded, kind: 'neutral' },
  PARKED: { text: TEXTS.handledParked, kind: 'error' },
  NONE: { text: TEXTS.handledNone, kind: 'neutral' },
  UNKNOWN: { text: TEXTS.handledUnknown, kind: 'warning' },
};

function handledWith(taker: Taker, tt: Text): Record<string, unknown> {
  return {
    time: taker.at ? showTime(taker.at) : '—',
    reason: reasonText(taker.reasonCode, tt),
    n: taker.attempts,
  };
}

/** The code is for whoever reads the logs; the one that is there most often is said in words, too. */
function reasonText(code: string | undefined, tt: Text): string {
  if (!code) {
    return tt(TEXTS.reasonNone);
  }
  return code === 'EVENT_HANDLER_FAILED' || code === 'COMMAND_HANDLER_FAILED'
    ? tt(TEXTS.reasonHandlerFailed, { code }) : code;
}

/**
 * What the message says. The text comes as the runtime wrote it and is shown so: read as JSON here, a long number would
 * lose its last digits. A value that is not shown stands out from the text, which may say anything.
 */
function Content(props: {
  payload: PlatformMessagePayloadDto | null; loading: boolean; error: Error | null; onShow: () => void; tt: Text;
}): JSX.Element {
  const { Alert, Button } = useUIStrict();
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  const { payload, tt } = props;
  return (
    <section style={{ marginTop: t.space.md }}>
      <h3 style={{ margin: `0 0 ${t.space.xs}`, fontSize: t.typography.titleSmall.fontSize }}>{tt(TEXTS.content)}</h3>
      {payload ? (
        <pre
          data-testid="platform-message-content"
          style={{
            margin: 0,
            padding: t.space.sm,
            maxHeight: 420,
            overflow: 'auto',
            whiteSpace: 'pre-wrap',
            overflowWrap: 'anywhere',
            borderRadius: t.shape.md,
            border: `1px solid ${t.colors.border.subtle}`,
          }}
        >
          {payload.parts.map((part, index) => (part.masked === undefined
            ? <span key={index}>{part.text}</span>
            : (
              <mark
                key={index}
                style={{
                  padding: `0 ${t.space.xs}`,
                  borderRadius: t.shape.sm,
                  color: t.colors.text.primary,
                  background: `color-mix(in srgb, ${t.colors.status.warning} 24%, ${t.colors.surface.elevated})`,
                }}
              >
                {tt(TEXTS.masked, { what: maskedText(part.masked, tt) })}
              </mark>
            )))}
        </pre>
      ) : (
        <>
          <p style={{ margin: `0 0 ${t.space.sm}`, color: t.colors.text.secondary }}>{tt(TEXTS.contentHint)}</p>
          {props.error ? <Alert severity="error">{lookFailureText(props.error, tt)}</Alert> : null}
          <Button
            variant="secondary"
            onClick={props.onShow}
            loading={props.loading}
            disabled={props.loading}
            data-testid="platform-message-show-content"
          >
            {tt(TEXTS.showContent)}
          </Button>
        </>
      )}
    </section>
  );
}

const MASKED: Readonly<Record<string, I18nTuple>> = {
  personal: TEXTS.maskedPersonal,
  secret: TEXTS.maskedSecret,
  credential: TEXTS.maskedSecret,
  unclassified: TEXTS.maskedUnclassified,
  'schema-unknown': TEXTS.maskedSchemaUnknown,
};

function maskedText(why: string, tt: Text): string {
  const known = MASKED[why];
  return known ? tt(known) : why;
}

function Step(props: { kind: StatusKind; title: ReactNode; children?: ReactNode }): JSX.Element {
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  const color = props.kind === 'neutral' ? t.colors.border.strong : t.colors.status[props.kind];
  return (
    <li style={{ display: 'grid', gridTemplateColumns: '14px minmax(0, 1fr)', gap: t.space.sm, marginTop: t.space.sm }}>
      <span
        aria-hidden="true"
        style={{ width: 10, height: 10, marginTop: 6, borderRadius: t.shape.full, background: color }}
      />
      <div>
        <div style={{ color: t.colors.text.primary, fontWeight: 700 }}>{props.title}</div>
        <div style={{ color: t.colors.text.secondary }}>{props.children}</div>
      </div>
    </li>
  );
}
