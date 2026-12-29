/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { type ReactNode, useMemo } from 'react';
import {
  AuthCapabilityType,
  type AuthCapability,
  type AuthRoutePolicy,
} from '@brix-sdk/runtime-sdk-api-web';
import { useAuth, useRuntimeContext } from '@brix-sdk/runtime-sdk-react';

export interface PlatformAuthGuardProps {
  children: ReactNode;
  loadingFallback?: ReactNode;
  permissions?: readonly string[];
}

/**
 * Shows a page of the platform console to whoever is signed in there, and has the `permissions` when any are named
 * (frontend BRX-FE-ROUTE-002). The Host does the rest before it shows the page: it checks the permissions of the manifest,
 * and sends whoever is not signed in through the identity protocol surface (BRX-FE-AUTH-003).
 */
export function PlatformAuthGuard(props: PlatformAuthGuardProps): JSX.Element {
  const { isAuthenticated, isLoading } = useAuth();
  const context = useRuntimeContext();
  const auth = useMemo(
    () => context.getCapability<AuthCapability>(AuthCapabilityType),
    [context],
  );

  if (isLoading) return <>{props.loadingFallback ?? <GuardLoading />}</>;
  const routePolicy: AuthRoutePolicy = {
    allowedContexts: ['platform'],
    tenantContext: 'forbidden',
    permissions: props.permissions,
  };
  const decision = auth?.canAccessRoute(routePolicy);
  if (!isAuthenticated || !decision?.allowed) {
    return (
      <div role="alert" style={{ padding: 24, color: '#b91c1c', fontFamily: 'system-ui, sans-serif' }}>
        {isAuthenticated ? 'Your account cannot open this page.' : 'Sign in to open this page.'}
      </div>
    );
  }
  return <>{props.children}</>;
}

function GuardLoading(): JSX.Element {
  return (
    <div style={{ padding: 24, color: '#64748b', fontFamily: 'system-ui, sans-serif' }}>
      Loading...
    </div>
  );
}
