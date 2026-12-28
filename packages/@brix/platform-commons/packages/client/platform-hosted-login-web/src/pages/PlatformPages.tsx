/**
 * @file Pages of the platform's administrators
 * @description Everything below `/auth/platform/`. No page here leads to a staff page, and none there
 * leads here (identity-auth BRX-IA-FLOW-005).
 */

import type { AskPasskey, CreatePasskey } from '../passkey';
import type { PlatformLoginRepository } from '../repositories/PlatformLoginRepository';
import type { PlatformRecoveryRepository } from '../repositories/PlatformRecoveryRepository';
import type { PlatformSetupRepository } from '../repositories/PlatformSetupRepository';
import { PlatformLoginErrorPage, PlatformLoginPage } from './PlatformLogin';
import { PlatformRecoveryPage } from './PlatformRecovery';
import { PlatformSetupFlow } from './PlatformSetupFlow';

export interface PlatformServices {
  readonly login: PlatformLoginRepository;
  readonly recovery: PlatformRecoveryRepository;
  readonly setup: PlatformSetupRepository;
  readonly askPasskey: AskPasskey;
  readonly createPasskey: CreatePasskey;
}

export function PlatformPages({ services, location, navigate, linkToken, loginError }: {
  readonly services: PlatformServices;
  readonly location: Pick<Location, 'pathname' | 'origin'>;
  readonly navigate: (url: string) => void;
  readonly linkToken: string | null;
  /** Why a login came to nothing, for its error page. */
  readonly loginError: string;
}) {
  const { login, recovery, setup, askPasskey, createPasskey } = services;
  if (location.pathname.startsWith('/auth/platform/error')) {
    return <PlatformLoginErrorPage reason={loginError} navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/recovery')) {
    return <PlatformRecoveryPage repository={recovery} navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/setup')) {
    return <PlatformSetupFlow repository={setup} createPasskey={createPasskey} token={linkToken} navigate={navigate} />;
  }
  return <PlatformLoginPage repository={login} askPasskey={askPasskey} navigate={navigate} origin={location.origin} />;
}
