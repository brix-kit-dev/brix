/**
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
/**
 * @file NavigationCapabilityImpl Unit Tests
 * @description The navigation capability with the page registry and the policy that a host gives it; only the browser's
 *   address bar is a stand-in
 * @module @brix-sdk/platform-navigation-web/test
 */

import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { PageChangeEvent, RouterServiceLike } from '@brix-sdk/runtime-sdk-api-web';
import { GovernancePolicyImpl } from './GovernancePolicy';
import { NavigationCapabilityImpl } from './NavigationCapabilityImpl';
import { PageRegistry } from './PageRegistry';

/** An address bar: where the browser is, and how it got there. */
class AddressBar implements RouterServiceLike {
  url = '/tenant';
  readonly visits: { url: string; replace?: boolean }[] = [];
  readonly goBack = vi.fn();
  private readonly listeners = new Set<(url: string) => void>();

  navigate(url: string, options?: { replace?: boolean }): void {
    this.visits.push({ url, replace: options?.replace });
    this.url = url;
    this.listeners.forEach(listener => listener(url));
  }

  getCurrentUrl(): string {
    return this.url;
  }

  getCurrentPath(): string {
    return this.url.split('?')[0];
  }

  getQueryParams(): Record<string, string> {
    return Object.fromEntries(new URLSearchParams(this.url.split('?')[1] ?? ''));
  }

  onUrlChange(listener: (url: string) => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }
}

describe('NavigationCapabilityImpl', () => {
  let browser: AddressBar;
  let navigation: NavigationCapabilityImpl;

  beforeEach(() => {
    const pages = new PageRegistry();
    pages.registerMany([
      { pageId: 'tenant:home', urlPattern: '/tenant', pluginId: 'platform-tenant' },
      {
        pageId: 'tenant:member',
        urlPattern: '/tenant/members/:memberId',
        pluginId: 'platform-tenant',
        metadata: { permissions: ['tenant:member:read'] },
      },
      {
        pageId: 'tenant:audit',
        urlPattern: '/tenant/audit',
        pluginId: 'platform-tenant',
        metadata: { permissions: ['tenant:audit:read'] },
      },
    ]);
    browser = new AddressBar();
    navigation = new NavigationCapabilityImpl({
      routerService: browser,
      pageRegistry: pages,
      governancePolicy: new GovernancePolicyImpl(pages, { userPermissions: ['tenant:member:read'] }),
      pluginId: 'platform-tenant',
    });
  });

  it('opens a page by its id, with its parameters in the path and the others in the query', async () => {
    const result = await navigation.requestNavigate('tenant:member', { memberId: '42', tab: 'role' });

    expect(result).toEqual({ success: true });
    expect(browser.visits).toEqual([{ url: '/tenant/members/42?tab=role', replace: false }]);
    expect(navigation.getCurrentPageId()).toBe('tenant:member');
    expect(navigation.getPageParams()).toEqual({ tab: 'role' });
  });

  it('puts a page in the place of the one that is open when it is asked to', async () => {
    await navigation.requestNavigate('tenant:home', undefined, { replace: true });

    expect(browser.visits).toEqual([{ url: '/tenant', replace: true }]);
  });

  it('opens no page that the user has no permission for', async () => {
    const result = await navigation.requestNavigate('tenant:audit');

    expect(result).toMatchObject({ success: false, reason: 'permission_denied' });
    expect(navigation.canNavigate('tenant:audit')).toBe(false);
    expect(browser.visits).toEqual([]);
  });

  it('opens no page that nobody has registered, and none without a parameter of its path', async () => {
    expect(await navigation.requestNavigate('tenant:unknown')).toMatchObject({ success: false });
    expect(navigation.canNavigate('tenant:unknown')).toBe(false);
    expect(await navigation.requestNavigate('tenant:member', { tab: 'role' }))
      .toMatchObject({ success: false, reason: 'host_rejected' });
    expect(browser.visits).toEqual([]);
  });

  it('tells of each change to another page, until nobody listens any more', () => {
    const changes: PageChangeEvent[] = [];
    const stop = navigation.onPageChange(event => changes.push(event));

    navigation.navigate('/tenant/members/42');
    navigation.navigate('/tenant/members/43');
    stop();
    navigation.navigate('/tenant');

    expect(changes).toEqual([
      { pageId: 'tenant:member', params: {}, fromPageId: 'tenant:home', navigationType: 'push' },
    ]);
  });

  it('hears nothing of the browser once it is destroyed', () => {
    const changed = vi.fn();
    navigation.onPageChange(changed);

    navigation.destroy();
    browser.navigate('/tenant/audit');

    expect(changed).not.toHaveBeenCalled();
  });

  it('goes back as the browser does', async () => {
    navigation.goBack();

    expect(await navigation.requestGoBack()).toEqual({ success: true });
    expect(browser.goBack).toHaveBeenCalledTimes(2);
  });
});
