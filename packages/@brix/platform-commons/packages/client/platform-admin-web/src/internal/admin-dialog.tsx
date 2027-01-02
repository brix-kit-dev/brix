/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file The dialog in which an administrator adds, resets or revokes another, or takes a tenant out of use: what happens
 * at once, what has to be typed, why it has not been done, and what comes next when it has.
 */

import { useEffect, useRef, type ReactNode } from 'react';
import { useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { I18N_KEYS, type I18nTuple, type makeT } from '../i18n';
import { failureText } from './failure-text';
import { useUIStrict } from './ui-kit';

const TEXTS = I18N_KEYS.admins;

type Text = ReturnType<typeof makeT>;

/** What these codes mean to whoever does something here; the first ones are of administrators. */
const REFUSALS: Readonly<Record<string, I18nTuple>> = {
  'platform-identity.email_registered': TEXTS.emailRegistered,
  'platform-identity.notification_provider_missing': TEXTS.cannotSend,
  'platform-identity.setup_base_url_not_configured': TEXTS.cannotSend,
  'notification.delivery.failed': TEXTS.notSent,
  'notification.delivery.unavailable': TEXTS.notSent,
  // Only of adding: a reset and a revocation are in the audit, or have not happened.
  'platform-admin.audit_write_failed': TEXTS.unrecorded,
  // The try before is still at it, or somebody else was in the way: the same button is right again.
  'endpoint.idempotency_in_progress': TEXTS.unclear,
  'persistence.lock_timeout': TEXTS.unclear,
  'persistence.optimistic_lock_conflict': TEXTS.unclear,
};

export interface AdminDialogProps {
  title: string;
  /** What happens as soon as somebody goes on. */
  effect: string;
  confirm: string;
  danger?: boolean;
  /** While the call is on its way, the dialog stays and nothing is sent twice. The fields have to be closed then, too. */
  sending: boolean;
  failure: Error | null;
  /** What a code means in this dialog alone. */
  refusals?: Readonly<Record<string, I18nTuple>>;
  /** What has been done and what comes next; there is nothing to type then. */
  done?: { said: string; next: string };
  tt: Text;
  onConfirm: () => void;
  onClose: () => void;
  /** The fields. */
  children: ReactNode;
  'data-testid': string;
}

export function AdminDialog(props: AdminDialogProps): JSX.Element {
  const { Alert, Button, Modal } = useUIStrict();
  const { tokens } = useTheme();
  const t = tokens as DesignTokens;
  const { done, failure, sending, tt, 'data-testid': testId } = props;
  const outcome = useRef<HTMLDivElement>(null);
  const isDone = done !== undefined;

  // The button that had the focus is closed or gone by now, and a small window may not show what is below the fields.
  useEffect(() => {
    if (failure || isDone) outcome.current?.focus();
  }, [failure, isDone]);

  function close(): void {
    if (!sending) props.onClose();
  }

  return (
    <Modal
      open
      title={done ? tt(TEXTS.sent) : props.title}
      onClose={close}
      closeOnEscape={!sending}
      closeOnOverlayClick={false}
      showCloseButton={!sending}
      data-testid={testId}
      footer={done ? (
        <Button onClick={close} data-testid={`${testId}-done`}>{tt(TEXTS.close)}</Button>
      ) : (
        <>
          <Button variant="text" onClick={close} disabled={sending} data-testid={`${testId}-cancel`}>
            {tt(TEXTS.cancel)}
          </Button>
          <Button
            variant={props.danger ? 'danger' : 'primary'}
            onClick={props.onConfirm}
            loading={sending}
            data-testid={`${testId}-submit`}
          >
            {props.confirm}
          </Button>
        </>
      )}
    >
      <div style={{ display: 'grid', gap: t.space.md, overflowWrap: 'anywhere' }}>
        {done ? (
          <div ref={outcome} tabIndex={-1} style={{ display: 'grid', gap: t.space.md }}>
            <Alert severity="success">{done.said}</Alert>
            <span>{done.next}</span>
          </div>
        ) : (
          <>
            <Alert severity="warning">{props.effect}</Alert>
            {props.children}
            {failure ? (
              <div ref={outcome} tabIndex={-1}>
                <Alert severity="error">{failureText(failure, tt, { ...REFUSALS, ...props.refusals }, TEXTS.unclear)}</Alert>
              </div>
            ) : null}
          </>
        )}
      </div>
    </Modal>
  );
}

/** One line that says something, without hidden characters, mail addresses and links: the server takes nothing else. */
export function isForTheAudit(text: string): boolean {
  return text.trim() !== '' && text.length <= 200 && !/[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}@]|:\/\//u.test(text);
}

/** A text that an audit keeps for good. */
export function AuditInput(props: {
  label: string;
  hint: string;
  value: string;
  onChange: (text: string) => void;
  /** Whether somebody has tried to go on: what is wrong is not told before. */
  tried: boolean;
  disabled: boolean;
  tt: Text;
  'data-testid': string;
}): JSX.Element {
  const { Input } = useUIStrict();
  const wrong = props.tried && !isForTheAudit(props.value);
  return (
    <Input
      label={props.label}
      value={props.value}
      onChange={(event) => props.onChange(event.target.value)}
      error={wrong}
      helperText={wrong ? props.tt(TEXTS.textInvalid) : props.hint}
      maxLength={200}
      disabled={props.disabled}
      autoComplete="off"
      required
      fullWidth
      data-testid={props['data-testid']}
    />
  );
}
