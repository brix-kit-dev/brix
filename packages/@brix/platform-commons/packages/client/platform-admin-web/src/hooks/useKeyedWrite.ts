/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useRef, useState } from 'react';
import { createIdempotencyKeys } from '../internal/idempotency-keys';

export interface KeyedWrite<Content, Answer> {
  loading: boolean;
  /** How the last try failed, until the next one. */
  error: Error | null;
  /** Rejects as the write does. */
  send: (content: Content) => Promise<Answer>;
}

/** The write of one form. A retry of the same content keeps its key for as long as the form lives. */
export function useKeyedWrite<Content, Answer>(
  write: (content: Content, idempotencyKey: string) => Promise<Answer>,
): KeyedWrite<Content, Answer> {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<Error | null>(null);
  const keys = useRef(createIdempotencyKeys());

  async function send(content: Content): Promise<Answer> {
    setLoading(true);
    setError(null);
    try {
      const answer = await write(content, keys.current.keyFor(content));
      keys.current.done();
      return answer;
    } catch (e) {
      const failure = e instanceof Error ? e : new Error(String(e));
      setError(failure);
      throw failure;
    } finally {
      setLoading(false);
    }
  }

  return { loading, error, send };
}
