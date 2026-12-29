/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useEffect, type ReactNode } from 'react';
import { usePlatformBootstrap } from '../hooks/usePlatformBootstrap';
import { replaceThisPage } from '../internal/replace-this-page';
import { PLATFORM_ADMIN_ROUTES } from '../constants';

export interface BootstrapOnlyGuardProps {
  children: ReactNode;
  loadingFallback?: ReactNode;
  /**
   * Full-page navigation to the console once the bootstrap is over. These pages run without the console's session; a
   * page load gives the console one, and with it the login with a passkey.
   */
  leave?: (url: string) => void;
}

export function BootstrapOnlyGuard({
  children,
  loadingFallback,
  leave = replaceThisPage,
}: BootstrapOnlyGuardProps): JSX.Element {
  const { status, error } = usePlatformBootstrap(true);
  const over = status?.open === false;
  useEffect(() => {
    if (over) leave(PLATFORM_ADMIN_ROUTES.DASHBOARD);
  }, [over, leave]);
  if (error) {
    return (
      <div role="alert" style={{ padding: 24, color: '#b91c1c', fontFamily: 'system-ui, sans-serif' }}>
        The server cannot say for now whether this page is open. Load it again in a minute. If that does not help, the
        reason is in the server's log.
      </div>
    );
  }
  if (!status || over) {
    return <>{loadingFallback ?? <GuardLoading />}</>;
  }
  return <>{children}</>;
}

function GuardLoading(): JSX.Element {
  return (
    <div style={{ padding: 24, color: '#64748b', fontFamily: 'system-ui, sans-serif' }}>
      Loading...
    </div>
  );
}
