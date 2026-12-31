/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file ResetPasswordDialog — lets another administrator set up again: what they signed in with is over, and a mail brings
 * them a new link (super-admin §8.2).
 */

import { useState } from 'react';
import { useI18n } from '@brix-sdk/runtime-sdk-react';
import { useResetPassword } from '../hooks/useResetPassword';
import { I18N_KEYS, I18N_NAMESPACE, makeT } from '../i18n';
import { AdminDialog, AuditInput, isForTheAudit } from '../internal/admin-dialog';
import type { PlatformAdminDto } from '../types';

const TEXTS = I18N_KEYS.admins;

export interface ResetPasswordDialogProps {
  admin: PlatformAdminDto;
  onClose: () => void;
}

export function ResetPasswordDialog(props: ResetPasswordDialogProps): JSX.Element {
  const { admin } = props;
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const { reset, loading, error } = useResetPassword();
  const [reason, setReason] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [tried, setTried] = useState(false);
  const [done, setDone] = useState(false);
  const person = { name: admin.username, email: admin.email };

  async function confirm(): Promise<void> {
    setTried(true);
    if (!isForTheAudit(reason) || !isForTheAudit(confirmation)) return;
    try {
      await reset(admin.adminId, { reason: reason.trim(), confirmation: confirmation.trim() });
    } catch {
      return; // The dialog says why.
    }
    setDone(true);
  }

  return (
    <AdminDialog
      title={tt(TEXTS.resetTitle, person)}
      effect={tt(TEXTS.resetEffect, person)}
      confirm={tt(TEXTS.resetConfirm)}
      danger
      sending={loading}
      failure={error}
      done={done ? { said: tt(TEXTS.resetDone, person), next: tt(TEXTS.resetNext) } : undefined}
      tt={tt}
      onConfirm={() => void confirm()}
      onClose={props.onClose}
      data-testid="super-admin-reset"
    >
      <AuditInput
        label={tt(TEXTS.resetReason)}
        hint={tt(TEXTS.resetReasonHint)}
        value={reason}
        onChange={setReason}
        tried={tried}
        disabled={loading}
        tt={tt}
        data-testid="super-admin-reset-reason"
      />
      <AuditInput
        label={tt(TEXTS.confirmation)}
        hint={tt(TEXTS.confirmationHint)}
        value={confirmation}
        onChange={setConfirmation}
        tried={tried}
        disabled={loading}
        tt={tt}
        data-testid="super-admin-reset-confirmation"
      />
    </AdminDialog>
  );
}
