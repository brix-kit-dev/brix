/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useKeyedWrite } from './useKeyedWrite';
import { useRepositories } from './useRepositories';
import type { CreatePlatformAdminRequest, CreatePlatformAdminResponse } from '../types';

export interface UseCreateSuperAdminResult {
  loading: boolean;
  error: Error | null;
  create: (req: CreatePlatformAdminRequest) => Promise<CreatePlatformAdminResponse>;
}

/** Adds a platform administrator; a mail brings them the link to their setup. */
export function useCreateSuperAdmin(): UseCreateSuperAdminResult {
  const { admin } = useRepositories();
  const { loading, error, send } = useKeyedWrite(admin.create);
  return { loading, error, create: send };
}
