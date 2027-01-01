/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import {
  PLATFORM_TENANT_ROUTES,
  PLATFORM_TENANT_UI_MANIFEST,
  createPlatformTenantMenuSnapshot,
  createPlatformTenantRouteSnapshot,
  validatePlatformTenantUiManifest,
} from './index';

describe('platform-tenant UI manifest', () => {
  it('serves no invitee page: FIRST_OWNER invitees use the hosted pages (identity-auth BRX-IA-ONBOARD-002)', () => {
    validatePlatformTenantUiManifest();

    expect(PLATFORM_TENANT_UI_MANIFEST.routes.map(route => route.routeId))
      .toEqual(['platform-tenant.console-home', 'platform-tenant.members']);
    expect(PLATFORM_TENANT_UI_MANIFEST.routes.some(route => route.path.startsWith('/platform/'))).toBe(false);
  });

  it('declares the staff console home as an Actor route admitted by tenant permissions', () => {
    const route = PLATFORM_TENANT_UI_MANIFEST.routes.find(item => item.routeId === 'platform-tenant.console-home');

    expect(route).toMatchObject({
      path: PLATFORM_TENANT_ROUTES.CONSOLE_HOME,
      componentExport: 'TenantConsoleHomePage',
      guardPolicy: 'actor-authenticated',
      authContext: 'actor',
      tenantContext: 'required',
      permissions: ['tenant:profile:read'],
    });
  });

  it('publishes a Host-consumable route snapshot', () => {
    const snapshot = createPlatformTenantRouteSnapshot();

    expect(snapshot.map(route => route.path)).toEqual(['/tenant', '/tenant/members']);
    expect(snapshot.every(route => route.element !== undefined)).toBe(true);
  });

  it('puts its pages on the menu, each for whoever may open it', () => {
    expect(createPlatformTenantMenuSnapshot().map(({ title, path, permission }) => ({ title, path, permission }))).toEqual([
      { title: '首页', path: '/tenant', permission: 'tenant:profile:read' },
      { title: '成员', path: '/tenant/members', permission: 'tenant:member:read' },
    ]);
  });

  it('refuses a page outside the staff console and a menu entry without a page', () => {
    const [home] = PLATFORM_TENANT_UI_MANIFEST.routes;
    const [entry] = PLATFORM_TENANT_UI_MANIFEST.menus;

    expect(() => validatePlatformTenantUiManifest({
      ...PLATFORM_TENANT_UI_MANIFEST, routes: [{ ...home, path: '/platform/members' }],
    })).toThrow('must be a page of the staff console');
    expect(() => validatePlatformTenantUiManifest({
      ...PLATFORM_TENANT_UI_MANIFEST, menus: [{ ...entry, pageId: 'platform-tenant:nowhere' }],
    })).toThrow('unknown pageId');
  });
});

