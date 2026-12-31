/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file RevokeSuperAdminDialog — ends another administrator's access to the platform (super-admin §8.2).
 */

import { useState } from 'react';
import { useI18n } from '@brix-sdk/runtime-sdk-react';
import { useRevokeSuperAdmin } from '../hooks/useRevokeSuperAdmin';
import { I18N_KEYS, I18N_NAMESPACE, makeT } from '../i18n';
import { AdminDialog, AuditInput, isForTheAudit } from '../internal/admin-dialog';
import type { PlatformAdminDto } from '../types';

const TEXTS = I18N_KEYS.admins;

export interface RevokeSuperAdminDialogProps {
  admin: PlatformAdminDto;
  onClose: () => void;
  /** Called when they have been revoked. */
  onDone: () => void;
}

export function RevokeSuperAdminDialog(props: RevokeSuperAdminDialogProps): JSX.Element {
  const { admin } = props;
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const { revoke, loading, error } = useRevokeSuperAdmin();
  const [reason, setReason] = useState('');
  const [tried, setTried] = useState(false);

  async function confirm(): Promise<void> {
    setTried(true);
    if (!isForTheAudit(reason)) return;
    try {
      await revoke(admin.adminId, { reason: reason.trim() });
    } catch {
      return; // The dialog says why.
    }
    props.onDone();
  }

  return (
    <AdminDialog
      title={tt(TEXTS.revokeTitle, { name: admin.username })}
      effect={tt(TEXTS.revokeEffect)}
      confirm={tt(TEXTS.revoke)}
      danger
      sending={loading}
      failure={error}
      tt={tt}
      onConfirm={() => void confirm()}
      onClose={props.onClose}
      data-testid="super-admin-revoke"
    >
      <AuditInput
        label={tt(TEXTS.revokeReason)}
        hint={tt(TEXTS.revokeReasonHint)}
        value={reason}
        onChange={setReason}
        tried={tried}
        disabled={loading}
        tt={tt}
        data-testid="super-admin-revoke-reason"
      />
    </AdminDialog>
  );
}
