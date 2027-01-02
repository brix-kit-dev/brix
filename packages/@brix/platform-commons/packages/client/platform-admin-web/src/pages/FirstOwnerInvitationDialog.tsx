/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useEffect, useState } from 'react';
import { useI18n, useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { I18N_KEYS, I18N_NAMESPACE, makeT, type I18nTuple } from '../i18n';
import { failureText } from '../internal/failure-text';
import { UNRECORDED_LOOK } from '../internal/message-failure';
import { useUIStrict } from '../internal/ui-kit';
import { useFirstOwnerInvitation } from '../hooks/useFirstOwnerInvitation';
import type { FirstOwnerInvitationDto, PlatformTenantDto } from '../types';

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

const TEXTS = I18N_KEYS.tenant;

const INVITATION_TEXTS: Readonly<Record<string, I18nTuple>> = {
  PENDING: TEXTS.invitationPending,
  ACCEPTED: TEXTS.invitationAccepted,
  EXPIRED: TEXTS.invitationExpired,
  REVOKED: TEXTS.invitationRevoked,
};

export interface FirstOwnerInvitationDialogProps {
  open: boolean;
  tenant: PlatformTenantDto;
  currentInvitation?: FirstOwnerInvitationDto | null;
  onClose: () => void;
  onChanged?: (invitation: FirstOwnerInvitationDto | null) => void;
}

export function FirstOwnerInvitationDialog(
  props: FirstOwnerInvitationDialogProps,
): JSX.Element {
  const { Modal, Stack, Input, Alert, Button, message } = useUIStrict();
  const { tokens } = useTheme();
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const t = tokens as DesignTokens;
  const {
    create,
    current,
    loadCurrent,
    resend,
    revoke,
    loading,
    error,
  } = useFirstOwnerInvitation();

  const [inviteeEmail, setInviteeEmail] = useState('');
  const [locale, setLocale] = useState('');
  const [submitted, setSubmitted] = useState(false);
  const [failedLook, setFailedLook] = useState<unknown>(null);
  const latestInvitation = current ?? props.currentInvitation ?? null;
  // The server names the latest one whatever became of it; only one that still waits is in the way of another.
  const waitingInvitation = latestInvitation?.status === 'PENDING' ? latestInvitation : null;

  useEffect(() => {
    if (props.open) {
      setInviteeEmail(waitingInvitation?.inviteeEmail ?? '');
      setLocale('');
      setSubmitted(false);
    }
  }, [waitingInvitation?.inviteeEmail, props.open]);

  useEffect(() => {
    if (!props.open) return;
    let cancelled = false;
    loadCurrent(props.tenant.id)
      .then((invitation) => {
        if (!cancelled) {
          props.onChanged?.(invitation);
        }
      })
      .catch((failure: unknown) => {
        if (!cancelled) {
          setFailedLook(failure);
        }
      });
    return () => {
      cancelled = true;
    };
  }, [loadCurrent, props.open, props.tenant.id]);

  const emailInvalid =
    !inviteeEmail.trim() || !EMAIL_PATTERN.test(inviteeEmail.trim());

  function handleClose() {
    if (!loading) {
      props.onClose();
    }
  }

  async function handleCreateOrResend() {
    if (loading) return;
    setSubmitted(true);
    if (emailInvalid) return;
    try {
      const payload = {
        locale: locale.trim() || undefined,
      };
      const invitation = waitingInvitation
        ? await resend(props.tenant.id, payload)
        : await create(props.tenant.id, {
            inviteeEmail: inviteeEmail.trim(),
            ...payload,
          });
      message.success?.(tt(TEXTS.inviteSent));
      props.onChanged?.(invitation);
    } catch (e) {
      message.error?.(failureText(e, tt));
    }
  }

  async function handleRevoke() {
    if (loading || !waitingInvitation) return;
    try {
      await revoke(props.tenant.id, waitingInvitation.invitationId);
      message.success?.(tt(TEXTS.inviteRevoked));
      props.onChanged?.(null);
    } catch (e) {
      message.error?.(failureText(e, tt));
    }
  }

  return (
    <Modal
      open={props.open}
      title={tt(TEXTS.invite)}
      onClose={handleClose}
      onConfirm={handleCreateOrResend}
      confirmLoading={loading}
      confirmText={tt(waitingInvitation ? TEXTS.inviteResend : TEXTS.inviteSend)}
      cancelText={tt(I18N_KEYS.common.close)}
      data-testid="platform-tenant-first-owner-dialog"
    >
      <Stack direction="column" style={{ gap: t.space.md }}>
        <Alert severity="info">{tt(TEXTS.inviteNote)}</Alert>

        <div style={{ color: t.colors.text.secondary }}>
          {props.tenant.code} — {props.tenant.name}
        </div>

        <Input
          type="email"
          label={tt(TEXTS.inviteEmail)}
          value={inviteeEmail}
          onChange={(e) => setInviteeEmail(e.target.value)}
          required
          fullWidth
          disabled={waitingInvitation !== null || loading}
          error={submitted && emailInvalid}
          helperText={submitted && emailInvalid ? tt(TEXTS.inviteEmailInvalid) : ''}
          data-testid="platform-tenant-first-owner-email"
        />

        <Input
          type="text"
          label={tt(TEXTS.inviteLocale)}
          value={locale}
          onChange={(e) => setLocale(e.target.value)}
          fullWidth
          helperText={tt(TEXTS.inviteLocaleHint)}
          data-testid="platform-tenant-first-owner-locale"
        />

        {latestInvitation ? (
          <Alert severity="info" data-testid="platform-tenant-first-owner-state">
            {tt(INVITATION_TEXTS[latestInvitation.status] ?? TEXTS.invitationPending,
              { time: formatDate(latestInvitation.expiresAt) })}
          </Alert>
        ) : null}

        {error ? (
          <Alert severity="error" data-testid="platform-tenant-first-owner-error">
            {failureText(error, tt, error === failedLook ? UNRECORDED_LOOK : undefined)}
          </Alert>
        ) : null}

        {waitingInvitation ? (
          <Button
            variant="danger"
            onClick={handleRevoke}
            disabled={loading}
            data-testid="platform-tenant-first-owner-revoke"
          >
            {tt(TEXTS.inviteRevoke)}
          </Button>
        ) : null}
      </Stack>
    </Modal>
  );
}

function formatDate(value: string | null): string {
  if (!value) return '-';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}
