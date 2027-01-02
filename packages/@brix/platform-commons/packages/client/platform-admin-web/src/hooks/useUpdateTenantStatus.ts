/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useKeyedWrite } from './useKeyedWrite';
import { useRepositories } from './useRepositories';
import type { UpdateTenantStatusRequest } from '../types';

export interface UseUpdateTenantStatusResult {
  loading: boolean;
  error: Error | null;
  update: (id: string, req: UpdateTenantStatusRequest) => Promise<void>;
}

/** Takes a tenant out of use, or puts it back into use. */
export function useUpdateTenantStatus(): UseUpdateTenantStatusResult {
  const { tenant } = useRepositories();
  const { loading, error, send } = useKeyedWrite(
    ({ id, req }: { id: string; req: UpdateTenantStatusRequest }, key) => tenant.updateStatus(id, req, key));
  return { loading, error, update: (id, req) => send({ id, req }) };
}
