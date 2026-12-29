/* @vitest-environment jsdom */

import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, configure, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import {
  AuthCapabilityType,
  type AuthCapability,
  type AuthRouteDecision,
  type AuthRoutePolicy,
  type AuthState,
  type LoginCredentials,
  type LoginResult,
  type RuntimeContext,
  type User,
  type VerifiedAuthContext,
  type VerifiedSession,
} from '@brix-sdk/runtime-sdk-api-web';
import { PlatformAuthGuard } from './PlatformAuthGuard';
import { TenantAuthGuard } from './TenantAuthGuard';
import { BootstrapOnlyGuard } from './BootstrapOnlyGuard';

const bootstrapMock = vi.hoisted(() => ({
  state: {
    status: { open: true },
    result: null,
    loading: false,
    error: null,
    refreshStatus: vi.fn(),
    createFirstAdmin: vi.fn(),
    reset: vi.fn(),
  },
}));

vi.mock('../hooks/usePlatformBootstrap', () => ({
  usePlatformBootstrap: () => bootstrapMock.state,
}));

// A second is too short on a busy machine.
configure({ asyncUtilTimeout: 10_000 });

const user: User = {
  id: '1001',
  username: 'operator',
  roles: ['PLATFORM_SUPER_ADMIN'],
  permissions: ['platform:tenant:read'],
};

describe('platform-admin route guards', () => {
  afterEach(() => {
    cleanup();
    bootstrapMock.state = {
      status: { open: true },
      result: null,
      loading: false,
      error: null,
      refreshStatus: vi.fn(),
      createFirstAdmin: vi.fn(),
      reset: vi.fn(),
    };
    vi.clearAllMocks();
  });

  it('renders platform children only for a verified platform context', async () => {
    renderGuard(
      <PlatformAuthGuard>
        <span>platform-ok</span>
      </PlatformAuthGuard>,
      platformContext(),
      '/platform',
    );

    expect(await screen.findByText('platform-ok')).toBeTruthy();
  });

  it.each([
    ['whoever is signed in elsewhere', actorContext(), 'Your account cannot open this page.'],
    ['whoever is not signed in', null, 'Sign in to open this page.'],
  ])('shows a platform page to nobody else: %s stays where they are and is told', async (_, context, says) => {
    renderGuard(
      <Routes>
        <Route
          path="/platform"
          element={(
            <PlatformAuthGuard>
              <span>platform-ok</span>
            </PlatformAuthGuard>
          )}
        />
        <Route path="*" element={<span>somewhere else</span>} />
      </Routes>,
      context,
      '/platform',
      false,
    );

    expect((await screen.findByRole('alert')).textContent).toBe(says);
    expect(screen.queryByText('platform-ok')).toBeNull();
    expect(screen.queryByText('somewhere else')).toBeNull();
  });

  it('rejects platform context from tenant routes without switching to platform dashboard', async () => {
    renderGuard(
      <Routes>
        <Route
          path="/tenant"
          element={(
            <TenantAuthGuard>
              <span>tenant-ok</span>
            </TenantAuthGuard>
          )}
        />
        <Route path="/login" element={<span>tenant-login</span>} />
        <Route path="/platform" element={<span>platform-dashboard</span>} />
      </Routes>,
      platformContext(),
      '/tenant',
      false,
    );

    expect(await screen.findByText('tenant-login')).toBeTruthy();
    expect(screen.queryByText('platform-dashboard')).toBeNull();
  });

  it('allows bootstrap in Stage A when the browser still has a stale platform context', async () => {
    renderGuard(
      <Routes>
        <Route
          path="/platform/bootstrap"
          element={(
            <BootstrapOnlyGuard>
              <span>bootstrap-ok</span>
            </BootstrapOnlyGuard>
          )}
        />
      </Routes>,
      platformContext(),
      '/platform/bootstrap',
      false,
    );

    expect(await screen.findByText('bootstrap-ok')).toBeTruthy();
  });

  it('leaves the bootstrap for the console with a page load once it is over, which asks for a passkey', async () => {
    bootstrapMock.state = {
      ...bootstrapMock.state,
      status: { open: false, completedAt: '2026-08-03T13:00:00Z' },
    };
    const leave = vi.fn();

    renderGuard(
      <BootstrapOnlyGuard leave={leave}>
        <span>bootstrap-ok</span>
      </BootstrapOnlyGuard>,
      null,
      '/platform/bootstrap',
    );

    await waitFor(() => expect(leave.mock.calls).toEqual([['/platform']]));
    expect(screen.queryByText('bootstrap-ok')).toBeNull();
  });
});

function renderGuard(
  element: JSX.Element,
  activeContext: VerifiedAuthContext | null,
  initialPath: string,
  wrapRoutes = true,
): void {
  const runtimeContext: RuntimeContext = {
    moduleId: 'platform-admin',
    tenantId: '',
    getCapability: (capabilityType) => capabilityType === AuthCapabilityType
      ? authCapability(activeContext)
      : undefined,
  };
  const child = wrapRoutes
    ? (
      <Routes>
        <Route path={initialPath.split('?')[0]} element={element} />
      </Routes>
    )
    : element;

  render(
    <RuntimeContextProvider value={runtimeContext}>
      <MemoryRouter initialEntries={[initialPath]}>
        {child}
      </MemoryRouter>
    </RuntimeContextProvider>,
  );
}

function authCapability(activeContext: VerifiedAuthContext | null): AuthCapability {
  return {
    getCurrentUser: () => activeContext ? user : null,
    isAuthenticated: () => activeContext !== null && activeContext.kind !== 'bootstrap-setup',
    login: async (_credentials: LoginCredentials): Promise<LoginResult> => ({ success: true }),
    logout: async () => undefined,
    hasPermission: (permission: string) => activeContext?.permissions.includes(permission) ?? false,
    hasRole: (role: string) => user.roles.includes(role),
    getToken: () => {
      throw new Error('Guard must not read raw tokens');
    },
    getVerifiedSession: (): VerifiedSession => ({
      state: activeContext
        ? activeContext.kind === 'bootstrap-setup' ? 'challenge' : 'authenticated'
        : 'anonymous',
      activeContext,
      permissions: activeContext?.permissions ?? [],
    }),
    getActiveContext: () => activeContext,
    getVerifiedPlatformContext: () => activeContext?.kind === 'platform' ? activeContext : null,
    getVerifiedActorContext: () => activeContext?.kind === 'actor' ? activeContext : null,
    getVerifiedSubjectContext: () => activeContext?.kind === 'subject' ? activeContext : null,
    getVerifiedBootstrapContext: () => activeContext?.kind === 'bootstrap-setup' ? activeContext : null,
    canAccessRoute: (policy: AuthRoutePolicy): AuthRouteDecision => decide(activeContext, policy),
    getState: (): AuthState => ({
      isAuthenticated: activeContext !== null,
      user: activeContext ? user : null,
      tenant: activeContext?.kind === 'actor' || activeContext?.kind === 'subject'
        ? { id: activeContext.tenantId, name: 'Tenant 42' }
        : null,
      loading: false,
      dataScopes: [],
    }),
  };
}

function decide(
  activeContext: VerifiedAuthContext | null,
  policy: AuthRoutePolicy,
): AuthRouteDecision {
  if (!activeContext) {
    return { allowed: false, reason: 'anonymous' };
  }
  if (!policy.allowedContexts.includes(activeContext.kind)) {
    return { allowed: false, reason: 'context_mismatch' };
  }
  const hasTenant = activeContext.kind === 'actor' || activeContext.kind === 'subject';
  if (policy.tenantContext === 'forbidden' && hasTenant) {
    return { allowed: false, reason: 'tenant_forbidden' };
  }
  if (policy.tenantContext === 'required' && !hasTenant) {
    return { allowed: false, reason: 'tenant_required' };
  }
  return { allowed: true, reason: 'allowed' };
}

function platformContext(): VerifiedAuthContext {
  return {
    kind: 'platform',
    subjectId: '1001',
    sessionId: 'platform-session',
    permissions: ['platform:tenant:read'],
  };
}

function actorContext(): VerifiedAuthContext {
  return {
    kind: 'actor',
    subjectId: '1001',
    sessionId: 'actor-session',
    tenantId: '42',
    permissions: ['tenant:read'],
  };
}
