/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file Internal helper that builds memoised Repository instances using the
 *       runtime-injected HttpCapability via the React `useHttp` hook.
 *
 * Every domain hook in this package routes through here so that:
 *   1. Only one HttpCapability lookup happens per render.
 *   2. Repository instances are stable references (good for `useMemo`/`useCallback`).
 *   3. Tests can mock `useHttp` once and exercise all hooks transparently.
 */

import { useMemo } from 'react';
import { useHttp } from '@brix-sdk/runtime-sdk-react';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import {
  createPlatformAdminRepository,
  createPlatformAuditRepository,
  createPlatformBootstrapRepository,
  createPlatformLicenseRepository,
  createPlatformMessageRepository,
  createPlatformTenantRepository,
  type PlatformAdminRepository,
  type PlatformAuditRepository,
  type PlatformBootstrapRepository,
  type PlatformLicenseRepository,
  type PlatformMessageRepository,
  type PlatformTenantRepository,
} from '../repositories';

export interface PlatformAdminRepositoryBundle {
  bootstrap: PlatformBootstrapRepository;
  admin: PlatformAdminRepository;
  audit: PlatformAuditRepository;
  license: PlatformLicenseRepository;
  message: PlatformMessageRepository;
  tenant: PlatformTenantRepository;
}

export function useRepositories(): PlatformAdminRepositoryBundle {
  const http = useHttp();
  return useMemo(() => {
    // useHttp returns a structurally compatible wrapper; explicit cast
    // documents intent and avoids leaking the wrapper's surface upstream.
    const cap = http as unknown as HttpCapability;
    return {
      bootstrap: createPlatformBootstrapRepository(cap),
      admin: createPlatformAdminRepository(cap),
      audit: createPlatformAuditRepository(cap),
      license: createPlatformLicenseRepository(cap),
      message: createPlatformMessageRepository(cap),
      tenant: createPlatformTenantRepository(cap),
    };
  }, [http]);
}
