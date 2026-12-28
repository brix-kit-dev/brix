/**
 * @file Platform setup ViewModel
 * @description Drives the setup of a platform administrator (identity-auth BRX-IA-ONBOARD-001): open the
 * link, give the recovery code that it was asked for with, make one passkey or two, show the new recovery
 * codes, and complete once they are stored.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useSubmitGuard } from '@brix-sdk/runtime-sdk-react';
import type { CreatePasskey, NewPasskey } from '../passkey';
import type { PlatformSetupReply, PlatformSetupRepository } from '../repositories/PlatformSetupRepository';

/** What this page can no longer go on from. In the last two the link still works. */
const OVER = ['setup_invalid', 'setup_void', 'setup_expired', 'setup_superseded'] as const;

export type PlatformSetupView =
  'loading' | 'not_opened' | 'code' | 'passkeys' | 'codes' | 'done' | typeof OVER[number];

export interface PlatformSetupViewModel {
  readonly view: PlatformSetupView;
  /** Stable error code of the last step, for example `passkey_refused`. */
  readonly error: string | null;
  readonly submitting: boolean;
  readonly email: string;
  readonly firstSetup: boolean;
  readonly passkeys: readonly string[];
  readonly codes: readonly string[];
  /** Whether other codes were shown before these; they will not be set up. */
  readonly codesReplaced: boolean;
  /** Whether the setup is complete with other codes than those that were shown here. */
  readonly otherCodes: boolean;
  /** Opens the link again, after the server could not be asked. */
  open(): Promise<void>;
  /** Gives the recovery code that the link was asked for with. */
  confirm(code: string): Promise<void>;
  /** Makes a passkey; `nameOf` gives it its name once it is known where it is. */
  addPasskey(nameOf: (passkey: NewPasskey) => string): Promise<void>;
  showCodes(): Promise<void>;
  complete(): Promise<void>;
}

/** Whether nobody knows if the server did what it was asked: it did not say, or it did not hear from its own Owner. */
function isUnanswered(reply: PlatformSetupReply): reply is { readonly error: 'network' | 'unavailable' } {
  return reply.error === 'network' || reply.error === 'unavailable';
}

export function usePlatformSetup(
  repository: PlatformSetupRepository, createPasskey: CreatePasskey, linkToken: string | null,
): PlatformSetupViewModel {
  const [view, setView] = useState<PlatformSetupView>('loading');
  const [error, setError] = useState<string | null>(null);
  const [setup, setSetup] = useState<PlatformSetupReply>({});
  const token = useRef(linkToken);
  const { submitting, guard } = useSubmitGuard();

  /** Shows where the setup is. Without a setup there is only the link that did not work. */
  const show = useCallback((reply: PlatformSetupReply, failure: string | null = null) => {
    // Of a setup that is complete the server says no more than that, and the codes are not needed any more.
    setSetup((before) => (reply.step === 'done' ? { ...before, ...reply, codes: undefined } : reply));
    setView(!reply.step || reply.step === 'start' ? 'setup_invalid' : reply.step);
    setError(failure);
  }, []);

  const load = useCallback(async () => {
    const state = await repository.state();
    if (state.error || !token.current) {
      return state;
    }
    // A link always begins anew, even where this browser is in a setup already.
    const started = await repository.start(token.current);
    if (!started.error) {
      token.current = null;
    }
    return started;
  }, [repository]);

  const opened = useCallback((reply: PlatformSetupReply) => {
    if (!reply.error || reply.error === 'setup_invalid') {
      show(reply);
    } else {
      setView('not_opened');
      setError(reply.error);
    }
  }, [show]);

  useEffect(() => {
    let active = true;
    void load().then((reply) => active && opened(reply));
    return () => {
      active = false;
    };
  }, [load, opened]);

  const fail = (code: string = 'unavailable') => {
    const over = OVER.find((end) => end === code);
    if (over) {
      setView(over);
    }
    setError(code);
  };

  /** After a step that ends with where the setup is. */
  const goOn = (reply: PlatformSetupReply) => (reply.step ? show(reply) : fail(reply.error));

  /** The server may have what its lost answer said, so what it has is shown; without anything new, it did fail. */
  const catchUp = async (failure: string) => {
    const now = await repository.check();
    if (now.step === 'passkeys' || now.step === 'done') {
      const more = now.step === 'done' || (now.passkeys?.length ?? 0) > (setup.passkeys?.length ?? 0);
      show(now, more ? null : failure);
    } else {
      fail(now.error === 'setup_superseded' ? now.error : failure);
    }
  };

  const showCodes = async (failure: string | null = null) => {
    const reply = await repository.codes();
    if (reply.codes) {
      setSetup((before) => ({ ...before, ...reply, codesShown: before.codesShown || Boolean(before.codes) }));
      setView('codes');
      setError(failure);
    } else {
      goOn(reply);
    }
  };

  const addPasskey = async (nameOf: (passkey: NewPasskey) => string) => {
    const asked = await repository.challenge();
    if (!asked.publicKey) {
      goOn(asked);
      return;
    }
    const passkey = await createPasskey(asked.publicKey);
    if (passkey === 'already_registered') {
      await catchUp(passkey);
      return;
    }
    if (typeof passkey === 'string') {
      fail(passkey);
      return;
    }
    const added = await repository.add(passkey, nameOf(passkey));
    if (isUnanswered(added)) {
      await catchUp(added.error);
    } else {
      goOn(added);
    }
  };

  const complete = async () => {
    const reply = await repository.complete(setup.codesId ?? '');
    if (reply.step) {
      show(reply);
    } else if (reply.error === 'codes_replaced') {
      await showCodes(reply.error);
    } else if (reply.error === 'passkey_taken') {
      show({ ...setup, step: 'passkeys', passkeys: [], codes: undefined, codesShown: true }, reply.error);
    } else {
      fail(isUnanswered(reply) ? 'not_confirmed' : reply.error);
    }
  };

  /** One step at a time, and the message of the one before is gone while it runs. */
  const run = async (step: () => Promise<void>) => {
    await guard(async () => {
      setError(null);
      await step();
    });
  };

  return {
    view,
    error,
    submitting,
    email: setup.email ?? '',
    firstSetup: setup.firstSetup ?? true,
    passkeys: setup.passkeys ?? [],
    codes: setup.codes ?? [],
    codesReplaced: setup.codesShown ?? false,
    otherCodes: setup.otherCodes ?? false,
    open: () => run(async () => opened(await load())),
    confirm: (code) => run(async () => goOn(await repository.confirm(code))),
    addPasskey: (nameOf) => run(() => addPasskey(nameOf)),
    showCodes: () => run(showCodes),
    complete: () => run(complete),
  };
}
