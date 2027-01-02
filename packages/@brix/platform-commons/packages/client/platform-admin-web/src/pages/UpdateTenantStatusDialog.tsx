/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file UpdateTenantStatusDialog — takes a tenant out of use, or puts it back into use (super-admin §6, multi-tenant §1.2).
 */

import { useState } from 'react';
import { useI18n } from '@brix-sdk/runtime-sdk-react';
import { PLATFORM_TENANT_STATUS } from '../constants';
import { useUpdateTenantStatus } from '../hooks/useUpdateTenantStatus';
import { I18N_KEYS, I18N_NAMESPACE, makeT } from '../i18n';
import { AdminDialog, AuditInput, isForTheAudit } from '../internal/admin-dialog';
import type { PlatformTenantDto } from '../types';

const TEXTS = I18N_KEYS.tenantStatus;

const REFUSALS = {
  'platform-tenant.installation_quota_exceeded': TEXTS.full,
  'platform-tenant.tenant_status_not_changeable': TEXTS.notChangeable,
  'platform-admin.audit_write_failed': TEXTS.unrecorded,
};

export interface UpdateTenantStatusDialogProps {
  /** One that is out of use comes back; another one goes out of use. */
  tenant: PlatformTenantDto;
  onClose: () => void;
  /** Called when it has been done. */
  onDone: () => void;
}

export function UpdateTenantStatusDialog(props: UpdateTenantStatusDialogProps): JSX.Element {
  const { tenant } = props;
  const tt = makeT(useI18n(I18N_NAMESPACE).t);
  const { update, loading, error } = useUpdateTenantStatus();
  const [reason, setReason] = useState('');
  const [tried, setTried] = useState(false);
  const back = tenant.status === PLATFORM_TENANT_STATUS.DISABLED;

  async function confirm(): Promise<void> {
    setTried(true);
    if (!isForTheAudit(reason)) return;
    const status = back ? PLATFORM_TENANT_STATUS.ACTIVE : PLATFORM_TENANT_STATUS.DISABLED;
    try {
      await update(tenant.id, { status, reason: reason.trim() });
    } catch {
      return; // The dialog says why.
    }
    props.onDone();
  }

  return (
    <AdminDialog
      title={tt(back ? TEXTS.restoreTitle : TEXTS.disableTitle, { name: tenant.name })}
      effect={tt(back ? TEXTS.restoreEffect : TEXTS.disableEffect)}
      confirm={tt(back ? TEXTS.restore : TEXTS.disable)}
      danger={!back}
      sending={loading}
      failure={error}
      refusals={REFUSALS}
      tt={tt}
      onConfirm={() => void confirm()}
      onClose={props.onClose}
      data-testid="platform-tenant-status"
    >
      <AuditInput
        label={tt(back ? TEXTS.restoreReason : TEXTS.disableReason)}
        hint={tt(TEXTS.reasonHint)}
        value={reason}
        onChange={setReason}
        tried={tried}
        disabled={loading}
        tt={tt}
        data-testid="platform-tenant-status-reason"
      />
    </AdminDialog>
  );
}
