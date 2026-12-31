/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useKeyedWrite } from './useKeyedWrite';
import { useRepositories } from './useRepositories';
import type { RevokeAdminRequest } from '../types';

export interface UseRevokeSuperAdminResult {
  loading: boolean;
  error: Error | null;
  revoke: (id: string, req: RevokeAdminRequest) => Promise<void>;
}

/** Ends another administrator's access to the platform. */
export function useRevokeSuperAdmin(): UseRevokeSuperAdminResult {
  const { admin } = useRepositories();
  const { loading, error, send } = useKeyedWrite(
    ({ id, req }: { id: string; req: RevokeAdminRequest }, key) => admin.revoke(id, req, key));
  return { loading, error, revoke: (id, req) => send({ id, req }) };
}
