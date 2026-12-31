/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useKeyedWrite } from './useKeyedWrite';
import { useRepositories } from './useRepositories';
import type { ResetPasswordRequest } from '../types';

export interface UseResetPasswordResult {
  loading: boolean;
  error: Error | null;
  reset: (id: string, req: ResetPasswordRequest) => Promise<void>;
}

/** Lets another administrator set up again: what they signed in with is over at once, and a mail brings them a link. */
export function useResetPassword(): UseResetPasswordResult {
  const { admin } = useRepositories();
  const { loading, error, send } = useKeyedWrite(
    ({ id, req }: { id: string; req: ResetPasswordRequest }, key) => admin.resetPassword(id, req, key));
  return { loading, error, reset: (id, req) => send({ id, req }) };
}
