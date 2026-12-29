/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useEffect, useState } from 'react';
import { useI18n, useTheme } from '@brix-sdk/runtime-sdk-react';
import type { DesignTokens } from '@brix-sdk/runtime-sdk-api-web';
import { I18N_KEYS, I18N_NAMESPACE, makeT } from '../i18n';
import { useUIStrict } from '../internal/ui-kit';
import { useFirstOwnerInvitation } from '../hooks/useFirstOwnerInvitation';
import type { FirstOwnerInvitationDto, PlatformTenantDto } from '../types';

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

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
  const [locale, setLocale] = useState('en-US');
  const [submitted, setSubmitted] = useState(false);
  const latestInvitation = current ?? props.currentInvitation ?? null;
  // The server names the latest one whatever became of it; only one that still waits is in the way of another.
  const waitingInvitation = latestInvitation?.status === 'PENDING' ? latestInvitation : null;

  useEffect(() => {
    if (props.open) {
      setInviteeEmail(waitingInvitation?.inviteeEmail ?? '');
      setLocale('en-US');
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
      .catch(() => undefined);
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
      message.success?.('FIRST_OWNER invitation sent');
      props.onChanged?.(invitation);
    } catch (e) {
      message.error?.(whatToDo(e));
    }
  }

  /** The person who invites can do something about a refused address; any other failure says itself what it is. */
  function whatToDo(failure: unknown): string {
    const { response } = (failure ?? {}) as { response?: { errorCode?: unknown } | null };
    if (response?.errorCode === 'platform-tenant.first_owner_invitee_identity_not_eligible') {
      return tt(I18N_KEYS.tenant.inviteeNotEligible);
    }
    return failure instanceof Error ? failure.message : String(failure);
  }

  async function handleRevoke() {
    if (loading || !waitingInvitation) return;
    try {
      await revoke(props.tenant.id, waitingInvitation.invitationId);
      message.success?.('FIRST_OWNER invitation revoked');
      props.onChanged?.(null);
    } catch (e) {
      message.error?.(e instanceof Error ? e.message : String(e));
    }
  }

  return (
    <Modal
      open={props.open}
      title="FIRST_OWNER invitation"
      onClose={handleClose}
      onConfirm={handleCreateOrResend}
      confirmLoading={loading}
      confirmText={waitingInvitation ? 'Resend invitation' : 'Send invitation'}
      cancelText="Close"
      data-testid="platform-tenant-first-owner-dialog"
    >
      <Stack direction="column" style={{ gap: t.space.md }}>
        <Alert severity="info">
          Invitation links are delivered by managed email only.
        </Alert>

        <div style={{ color: t.colors.text.secondary }}>
          {props.tenant.code} — {props.tenant.name}
        </div>

        <Input
          type="email"
          label="Invitee email"
          value={inviteeEmail}
          onChange={(e) => setInviteeEmail(e.target.value)}
          required
          fullWidth
          disabled={waitingInvitation !== null || loading}
          error={submitted && emailInvalid}
          helperText={
            submitted && emailInvalid ? 'A valid invitee email is required' : ''
          }
          data-testid="platform-tenant-first-owner-email"
        />

        <Input
          type="text"
          label="Locale"
          value={locale}
          onChange={(e) => setLocale(e.target.value)}
          fullWidth
          data-testid="platform-tenant-first-owner-locale"
        />

        {latestInvitation ? (
          <Alert severity="success" data-testid="platform-tenant-first-owner-state">
            Invitation {latestInvitation.status}; expires at{' '}
            {formatDate(latestInvitation.expiresAt)}
          </Alert>
        ) : null}

        {error ? (
          <Alert severity="error" data-testid="platform-tenant-first-owner-error">
            {whatToDo(error)}
          </Alert>
        ) : null}

        {waitingInvitation ? (
          <Button
            variant="danger"
            onClick={handleRevoke}
            disabled={loading}
            data-testid="platform-tenant-first-owner-revoke"
          >
            Revoke current invitation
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
