/**
 * @file Platform account ViewModel
 * @description Drives the page on which platform administrators look after their own passkeys and recovery codes
 * (identity-auth BRX-IA-CRED-002, BRX-IA-CRED-004): sign in when the last login is too old, add and remove
 * passkeys, and take new recovery codes into use once they are stored.
 */

import { useCallback, useEffect, useState } from 'react';
import { useSubmitGuard } from '@brix-sdk/runtime-sdk-react';
import type { AskPasskey, CreatePasskey, NameOf } from '../passkey';
import type { PlatformAccountReply, PlatformAccountRepository } from '../repositories/PlatformAccountRepository';
import { isUnanswered } from '../repositories/platformApi';
import { signInWithPasskey, type PlatformLoginRepository } from '../repositories/PlatformLoginRepository';

export interface PlatformAccountServices {
  readonly account: PlatformAccountRepository;
  readonly login: PlatformLoginRepository;
  readonly askPasskey: AskPasskey;
  readonly createPasskey: CreatePasskey;
}

export type PlatformAccountChange = 'passkey_added' | 'passkey_removed' | 'codes_replaced';

/** What was not changed although the person asked for it, or what nobody knows of. */
export type PlatformAccountMiss = PlatformAccountChange | 'passkeys_unsure' | 'codes_unsure';

export interface PlatformAccountViewModel {
  /** `verify`: the person has to sign in with a passkey, now or again. */
  readonly view: 'loading' | 'unavailable' | 'verify' | 'account' | 'codes';
  /** Stable error code of the last step, for example `passkey_taken`. */
  readonly error: string | null;
  /** What the last step has changed. */
  readonly changed: PlatformAccountChange | null;
  /** What it has not, for a person who may hold a passkey or codes now that do not work. */
  readonly missed: PlatformAccountMiss | null;
  readonly submitting: boolean;
  readonly account: PlatformAccountReply;
  readonly codes: readonly string[];
  load(): Promise<void>;
  verify(): Promise<void>;
  addPasskey(nameOf: NameOf): Promise<void>;
  removePasskey(id: string): Promise<void>;
  showCodes(): Promise<void>;
  /** The person has stored the new codes, so they take the place of those before. */
  activateCodes(): Promise<void>;
  /** Goes back to the account; the codes before go on working, unless the new ones may be in use already. */
  leaveCodes(): Promise<void>;
}

/** After these the page is out of date: another tab did something, or another person signed in. */
const OUT_OF_DATE = ['visit_superseded', 'last_passkey', 'codes_replaced', 'already_registered'];

/** These say all that there is to say about a change that was refused. */
const COMPLETE = ['passkey_taken', 'last_passkey', 'codes_replaced'];

/** After these the page with the new recovery codes is over; after others the person may press its button again. */
const NO_CODES_ANY_MORE = ['verification_needed', 'visit_superseded', 'codes_replaced'];

interface NewCodes extends PlatformAccountReply {
  /** Whether they may be in use already: the server was told to, and there was no answer. */
  readonly unsure?: boolean;
}

export function usePlatformAccount(
  { account: repository, login, askPasskey, createPasskey }: PlatformAccountServices,
): PlatformAccountViewModel {
  const [view, setView] = useState<PlatformAccountViewModel['view']>('loading');
  const [error, setError] = useState<string | null>(null);
  const [changed, setChanged] = useState<PlatformAccountChange | null>(null);
  const [missed, setMissed] = useState<PlatformAccountMiss | null>(null);
  const [account, setAccount] = useState<PlatformAccountReply>({});
  const [newCodes, setNewCodes] = useState<NewCodes>({});
  const { submitting, guard } = useSubmitGuard();

  const show = useCallback((reply: PlatformAccountReply) => {
    setNewCodes({});
    if (reply.passkeys) {
      setAccount(reply);
      setView('account');
    } else if (reply.error === 'verification_needed') {
      setAccount({});
      setView('verify');
    } else {
      setView('unavailable');
      setError(reply.error ?? 'unavailable');
    }
  }, []);

  useEffect(() => {
    let active = true;
    void repository.account().then((reply) => active && show(reply));
    return () => {
      active = false;
    };
  }, [repository, show]);

  /** Shows the account anew, and says so when it is that of somebody else, who has signed in in another tab. */
  const load = async () => {
    const now = await repository.account();
    show(now);
    const isAnother = Boolean(account.email && now.email && account.email !== now.email);
    if (isAnother) {
      setError('visit_superseded');
    }
    return { now, isAnother };
  };

  const fail = async (code: string = 'unavailable') => {
    if (code === 'verification_needed') {
      show({ error: code });
      return;
    }
    if (OUT_OF_DATE.includes(code) && (await load()).isAnother) {
      return;
    }
    setError(code);
  };

  /** After a step that was to change the account. When its answer was lost, only the account knows whether it did. */
  const end = async (
    reply: PlatformAccountReply, change: PlatformAccountChange, isIn: (account: PlatformAccountReply) => boolean,
  ) => {
    if (reply.error && !isUnanswered(reply)) {
      setMissed(COMPLETE.includes(reply.error) ? null : change);
      await fail(reply.error);
      return;
    }
    const { now, isAnother } = await load();
    if (isAnother) {
      return;
    }
    if (!reply.error || isIn(now)) {
      setChanged(change);
    } else if (now.passkeys) {
      setError(reply.error);
      setMissed(change);
    } else {
      setMissed('passkeys_unsure');
    }
  };

  const addPasskey = async (nameOf: NameOf) => {
    const asked = await repository.challenge();
    if (!asked.publicKey) {
      await fail(asked.error);
      return;
    }
    const passkey = await createPasskey(asked.publicKey);
    if (typeof passkey === 'string') {
      await fail(passkey);
    } else {
      await end(await repository.add(passkey, nameOf(passkey)), 'passkey_added',
        ({ passkeys = [] }) => passkeys.some((known) => known.id === passkey.id));
    }
  };

  const removePasskey = async (id: string) => end(await repository.remove(id), 'passkey_removed',
    ({ passkeys }) => passkeys?.every((known) => known.id !== id) ?? false);

  const showCodes = async () => {
    const reply = await repository.codes();
    if (reply.codes) {
      setNewCodes(reply);
      setView('codes');
    } else {
      await fail(reply.error);
    }
  };

  const activateCodes = async () => {
    const reply = await repository.stored(newCodes.codesId ?? '');
    const areStillShown = Boolean(reply.error) && !NO_CODES_ANY_MORE.includes(reply.error ?? '');
    if (isUnanswered(reply) || (newCodes.unsure && areStillShown)) {
      // They stay on the page: pressing the button again puts the same ones into use.
      setNewCodes({ ...newCodes, unsure: true });
      setError('not_confirmed');
    } else {
      await end(reply, 'codes_replaced', () => true);
      if (newCodes.unsure && reply.error && !COMPLETE.includes(reply.error)) {
        setMissed('codes_unsure');
      }
    }
  };

  const leaveCodes = async () => {
    if (!newCodes.unsure) {
      setNewCodes({});
      setView('account');
      return;
    }
    // The person has both in hand, and the time tells which ones work.
    const { now, isAnother } = await load();
    if (!now.passkeys) {
      setMissed('codes_unsure');
    } else if (!isAnother && now.recoveryCodesMadeAt !== account.recoveryCodesMadeAt) {
      setChanged('codes_replaced');
    } else if (!isAnother) {
      setMissed('codes_replaced');
    }
  };

  const verify = async () => {
    const signedIn = await signInWithPasskey(login, askPasskey);
    if (typeof signedIn === 'string') {
      setError(signedIn);
    } else {
      await load();
    }
  };

  /** One step at a time, and what was said about the one before is gone while it runs. */
  const run = async (step: () => Promise<unknown>) => {
    await guard(async () => {
      setError(null);
      setChanged(null);
      await step();
    });
  };

  /** What was missed before is of interest until the person does something else than to sign in or to load again. */
  const begin = (step: () => Promise<unknown>) => run(async () => {
    setMissed(null);
    await step();
  });

  return {
    view,
    error,
    changed,
    missed,
    submitting,
    account,
    codes: newCodes.codes ?? [],
    load: () => run(load),
    verify: () => run(verify),
    addPasskey: (nameOf) => begin(() => addPasskey(nameOf)),
    removePasskey: (id) => begin(() => removePasskey(id)),
    showCodes: () => begin(showCodes),
    activateCodes: () => begin(activateCodes),
    leaveCodes: () => begin(leaveCodes),
  };
}
