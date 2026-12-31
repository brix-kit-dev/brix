/**
 * @file Pages of the platform's administrators
 * @description Everything below `/auth/platform/`. No page here leads to a staff page, and none there
 * leads here (identity-auth BRX-IA-FLOW-005).
 */

import { useState } from 'react';
import type { PlatformAccountServices } from '../hooks/usePlatformAccount';
import type { PlatformRecoveryRepository } from '../repositories/PlatformRecoveryRepository';
import type { PlatformSetupRepository } from '../repositories/PlatformSetupRepository';
import { PlatformAccountPage } from './PlatformAccount';
import { PlatformLoginErrorPage, PlatformLoginPage, PlatformSignedOutPage } from './PlatformLogin';
import { PlatformRecoveryPage } from './PlatformRecovery';
import { PlatformSetupFlow } from './PlatformSetupFlow';
import { PlatformVerifiedPage, PlatformVerifyPage } from './PlatformVerify';

export interface PlatformServices extends PlatformAccountServices {
  readonly recovery: PlatformRecoveryRepository;
  readonly setup: PlatformSetupRepository;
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
  // Who has only one passkey may register the second right after the login, and then goes on to where they wanted.
  const [afterwards, setAfterwards] = useState<string | null>(null);
  if (afterwards || location.pathname.startsWith('/auth/platform/account')) {
    return (
      <PlatformAccountPage services={services}
        goOn={(continueUrl) => navigate(afterwards ?? continueUrl ?? '/bff/platform/login')} />
    );
  }
  if (location.pathname.startsWith('/auth/platform/error')) {
    return <PlatformLoginErrorPage reason={loginError} navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/signed-out')) {
    return <PlatformSignedOutPage navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/verified')) {
    return <PlatformVerifiedPage />;
  }
  if (location.pathname.startsWith('/auth/platform/verify')) {
    return <PlatformVerifyPage repository={login} askPasskey={askPasskey} navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/recovery')) {
    return <PlatformRecoveryPage repository={recovery} navigate={navigate} />;
  }
  if (location.pathname.startsWith('/auth/platform/setup')) {
    return <PlatformSetupFlow repository={setup} createPasskey={createPasskey} token={linkToken} navigate={navigate} />;
  }
  return (
    <PlatformLoginPage repository={login} askPasskey={askPasskey} navigate={navigate} origin={location.origin}
      registerAnother={setAfterwards} />
  );
}
