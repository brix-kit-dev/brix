/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useRef, useState } from 'react';
import { useSubmitGuard } from '@brix-sdk/runtime-sdk-react';

/** A change that somebody makes in one dialog. */
export interface KeyedWrite<Content, Answer> {
  /** While it is, nothing is sent twice. */
  readonly sending: boolean;
  /** Why the last try has failed; `null` when there was none, and while the next one is under way. */
  readonly failure: unknown;
  /** What the server answered; `null` until the change is done. */
  readonly done: { readonly answer: Answer } | null;
  /** Sends it, and resolves whatever becomes of it. */
  send(content: Content): Promise<void>;
}

const NOTHING_YET = { failure: null, done: null };

/**
 * A change that the server does once for the same key (root BRX-RS-MANIFEST-018). The same content keeps its key for as
 * long as the dialog is open, so nothing happens twice when somebody tries again without knowing what became of it.
 * Other content is another change, and the server refuses it with a key that it has seen.
 */
export function useKeyedWrite<Content, Answer>(
  write: (content: Content, idempotencyKey: string) => Promise<Answer>,
): KeyedWrite<Content, Answer> {
  const { submitting, guard } = useSubmitGuard();
  const [outcome, setOutcome] = useState<Pick<KeyedWrite<Content, Answer>, 'failure' | 'done'>>(NOTHING_YET);
  const sent = useRef({ content: '', key: '' });

  function keyOf(content: Content): string {
    const text = JSON.stringify(content);
    if (sent.current.content !== text) {
      const random = crypto.getRandomValues(new Uint8Array(16));
      sent.current = { content: text, key: Array.from(random, (byte) => byte.toString(16).padStart(2, '0')).join('') };
    }
    return sent.current.key;
  }

  async function send(content: Content): Promise<void> {
    await guard(async () => {
      setOutcome(NOTHING_YET);
      try {
        setOutcome({ failure: null, done: { answer: await write(content, keyOf(content)) } });
      } catch (failure) {
        setOutcome({ failure, done: null });
      }
    });
  }

  return { sending: submitting, ...outcome, send };
}
