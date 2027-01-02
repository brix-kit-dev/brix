/**
 * @file Hosted login ViewModel
 * @description Drives the steps of the hosted login: loading, submitting, stable errors and
 * the hand-over to the authorization request once the last step succeeds.
 */

import { useCallback, useEffect, useState } from 'react';
import { useSubmitGuard } from '@brix-sdk/runtime-sdk-react';
import type {
  HostedLoginRepository,
  InvitationSummary,
  LoginOption,
  LoginStepName,
  LoginStepResponse,
} from '../repositories/HostedLoginRepository';

/** What these steps are for, when it is not a login that somebody begins at the login page. */
export type LoginPurpose =
  | { readonly kind: 'invitation'; readonly token: string | null }
  /** Whoever is signed in to the console confirms who they are. */
  | { readonly kind: 'confirmation' };

/** Where a purpose ends that came to nothing; a login from there on would be another one. */
const ENDS_AT = { invitation: 'invitation-invalid', confirmation: 'not-confirmed' } as const;

export interface HostedLoginViewModel {
  readonly step: LoginStepName | 'loading';
  /** Stable error code of the last step, for example `invalid_credentials`. */
  readonly error: string | null;
  readonly submitting: boolean;
  /** The identifier entered in this page, shown on the following steps. */
  readonly identifier: string | null;
  /** Tenants to choose from, each with a one-time ticket. */
  readonly options: readonly LoginOption[];
  /** The invitation this login accepts, in invitation mode. */
  readonly invitation: InvitationSummary | null;
  /** Whether somebody who is signed in confirms it, so that there is no other account to use. */
  readonly confirming: boolean;
  identify(identifier: string): Promise<void>;
  password(password: string): Promise<void>;
  totp(code: string): Promise<void>;
  select(ticket: string): Promise<void>;
  restart(): Promise<void>;
  signOut(): Promise<void>;
}

/** Only continues on this origin, so a response can never send the browser elsewhere. */
export function isSameOrigin(url: string, origin: string): boolean {
  try {
    return new URL(url, origin).origin === origin;
  } catch {
    return false;
  }
}

export function useHostedLogin(
  repository: HostedLoginRepository,
  navigate: (url: string) => void,
  origin: string,
  purpose?: LoginPurpose,
): HostedLoginViewModel {
  const [step, setStep] = useState<LoginStepName | 'loading'>('loading');
  const [error, setError] = useState<string | null>(null);
  const [identifier, setIdentifier] = useState<string | null>(null);
  const [options, setOptions] = useState<readonly LoginOption[]>([]);
  const [invitation, setInvitation] = useState<InvitationSummary | null>(null);
  const [contextId, setContextId] = useState<string | null>(null);
  const { submitting, guard } = useSubmitGuard();
  const kind = purpose?.kind;
  const invitationToken = purpose?.kind === 'invitation' ? purpose.token : null;
  const failedStep = kind ? ENDS_AT[kind] : 'identify';

  const apply = useCallback((response: LoginStepResponse) => {
    if (response.confirmation) {
      setIdentifier(response.confirmation.account);
      setContextId(response.confirmation.contextId);
    }
    if (response.invitation) {
      setInvitation(response.invitation);
      setIdentifier(response.invitation.inviteeEmail);
    }
    if (response.step === 'done' && response.continueUrl) {
      if (isSameOrigin(response.continueUrl, origin)) {
        navigate(response.continueUrl);
        return;
      }
      setStep('identify');
      setError('unavailable');
      return;
    }
    if (response.step) {
      setStep(response.step);
    }
    if (response.options) {
      setOptions(response.options);
    }
    setError(response.error ?? null);
  }, [navigate, origin]);

  useEffect(() => {
    let active = true;
    const load = async (): Promise<LoginStepResponse> => {
      if (kind === 'invitation' && !invitationToken) {
        // A reload has no token any more and resumes the invitation that the login session holds.
        return repository.invitation();
      }
      const state = await repository.state();
      if (kind === 'confirmation') {
        return repository.confirm();
      }
      return invitationToken ? repository.openInvitation(invitationToken) : state;
    };
    load()
      .then((response) => {
        if (active) {
          apply(response.step ? response : { ...response, step: failedStep });
        }
      })
      .catch(() => {
        if (active) {
          setStep(failedStep);
          setError('network');
        }
      });
    return () => {
      active = false;
    };
  }, [repository, apply, kind, failedStep, invitationToken]);

  const run = useCallback(async (action: () => Promise<LoginStepResponse>) => {
    await guard(async () => {
      try {
        const response = await action();
        if (kind === 'confirmation' && response.error === 'step_expired') {
          const anew = await repository.confirm();
          if (anew.confirmation && anew.confirmation.contextId !== contextId) {
            // Somebody else is signed in by now, or the same person to another tenant.
            apply({ step: 'not-confirmed', error: 'session_changed' });
          } else {
            apply(anew.error ? anew : { ...anew, error: 'step_expired' });
          }
        } else {
          apply(response);
        }
      } catch {
        setError('network');
      }
    });
  }, [guard, apply, kind, repository, contextId]);

  const sendPassword = (value: string) => {
    if (kind === 'confirmation') {
      return repository.confirmPassword(contextId ?? '', value);
    }
    return kind === 'invitation' ? repository.acceptPassword(invitation?.id ?? '', value) : repository.password(value);
  };
  const sendCode = (value: string) => {
    if (kind === 'confirmation') {
      return repository.confirmTotp(value);
    }
    return kind === 'invitation' ? repository.acceptTotp(invitation?.id ?? '', value) : repository.totp(value);
  };

  return {
    step,
    error,
    submitting,
    identifier,
    options,
    invitation,
    confirming: kind === 'confirmation',
    identify: async (value) => {
      setIdentifier(value.trim());
      await run(() => repository.identify(value));
    },
    password: (value) => run(() => sendPassword(value)),
    totp: (value) => run(() => sendCode(value.replace(/\s+/g, ''))),
    select: (ticket) => run(async () => {
      const response = await repository.select(ticket);
      if (response.error === 'ticket_invalid' || response.error === 'ticket_used') {
        // Tickets are one-time: fetch fresh ones and keep the error visible.
        const fresh = await repository.state();
        return { ...fresh, error: response.error };
      }
      return response;
    }),
    restart: async () => {
      setIdentifier(null);
      await run(() => repository.restart());
    },
    signOut: async () => {
      setIdentifier(null);
      await run(() => repository.signOut());
    },
  };
}
