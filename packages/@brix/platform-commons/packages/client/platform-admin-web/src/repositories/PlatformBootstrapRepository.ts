/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { PLATFORM_ADMIN_API, PLATFORM_BOOTSTRAP_SESSION } from '../constants';
import type {
  BootstrapCreateFirstAdminResponse,
  CreateFirstPlatformAdminRequest,
  PlatformBootstrapSessionRequest,
  PlatformBootstrapSessionResponse,
  PlatformBootstrapStatusResponse,
} from '../types';

export interface PlatformBootstrapRepository {
  status(): Promise<PlatformBootstrapStatusResponse>;
  /** Opens a bootstrap session at the BFF, which keeps its token; this page gets the CSRF token. */
  session(req: PlatformBootstrapSessionRequest): Promise<PlatformBootstrapSessionResponse>;
  /**
   * Creates the first platform administrator in the browser's bootstrap session. The backend keeps the answer under
   * the session and the key (standard-link plan point 10b-7): a retry under both gets it again and creates nothing
   * more.
   */
  createFirstAdmin(
    req: CreateFirstPlatformAdminRequest,
    csrfToken: string,
    idempotencyKey: string,
  ): Promise<BootstrapCreateFirstAdminResponse>;
}

export function createPlatformBootstrapRepository(
  http: HttpCapability,
): PlatformBootstrapRepository {
  return {
    async status() {
      return http.get<PlatformBootstrapStatusResponse>(
        PLATFORM_ADMIN_API.BOOTSTRAP_STATUS,
      );
    },
    async session(req) {
      // A whole address, because the HTTP capability puts "/api" before every path.
      return http.post<PlatformBootstrapSessionResponse>(
        `${window.location.origin}${PLATFORM_BOOTSTRAP_SESSION}`,
        req,
      );
    },
    async createFirstAdmin(req, csrfToken, idempotencyKey) {
      const response = await http.request<BootstrapCreateFirstAdminResponse>({
        url: PLATFORM_ADMIN_API.BOOTSTRAP_CREATE_FIRST_ADMIN,
        method: 'POST',
        headers: {
          'X-Brix-CSRF': csrfToken,
          'Idempotency-Key': idempotencyKey,
        },
        data: req,
      });
      return response.data;
    },
  };
}
