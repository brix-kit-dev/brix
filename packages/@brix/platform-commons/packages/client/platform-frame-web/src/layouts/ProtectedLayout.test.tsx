import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MuiDesignTokenResolver, muiUIAdapter } from '@brix-sdk/infra-adapter-ui-mui';
import { ThemeCapabilityType, UICapabilityType, type RuntimeContext } from '@brix-sdk/runtime-sdk-api-web';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { ThemeCapabilityImpl } from '../theme/ThemeCapabilityImpl';
import { defaultPreset } from '../theme/presets/defaultPreset';
import { ProtectedLayout, type ProtectedLayoutProps } from './ProtectedLayout';

const MENU: ProtectedLayoutProps['menuItems'] = [
  { key: 'home', label: 'Home', icon: 'home', path: '/console', order: 1 },
  {
    key: 'settings',
    label: 'System',
    icon: 'settings',
    order: 2,
    children: [
      { key: 'tenants', label: 'Tenants', path: '/console/tenants' },
      { key: 'one-tenant', label: 'One tenant', path: '/console/tenants/one', hidden: true },
    ],
  },
];

/** What a host gives to its pages, as far as the layout asks for it. */
function host(): RuntimeContext {
  const capabilities: Record<string, unknown> = {
    [UICapabilityType]: muiUIAdapter,
    [ThemeCapabilityType]: new ThemeCapabilityImpl({
      defaultMode: 'light',
      persist: false,
      presets: [defaultPreset],
      designTokenResolver: new MuiDesignTokenResolver(),
    }),
  };
  return { getCapability: (type: string) => capabilities[type] } as unknown as RuntimeContext;
}

function show(props: Partial<ProtectedLayoutProps> = {}) {
  const context = host();
  const calls = { onNavigate: vi.fn(), onLogout: vi.fn() };
  const layout = (more: Partial<ProtectedLayoutProps> = {}) => (
    <RuntimeContextProvider value={context}>
      <ProtectedLayout user={{ name: 'li.si' }} menuItems={MENU} currentPath="/console" {...calls} {...props} {...more}>
        <p>the page</p>
      </ProtectedLayout>
    </RuntimeContextProvider>
  );
  const page = render(layout());
  return { ...calls, again: (more: Partial<ProtectedLayoutProps>) => page.rerender(layout(more)) };
}

/** What a window of this width answers to a media query of the layout. */
function screenOf(width: number): void {
  vi.stubGlobal('matchMedia', (query: string) => ({
    matches: width <= Number(/max-width: (\d+)/.exec(query)?.[1] ?? 0),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
  }));
}

beforeEach(() => screenOf(1280));
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe('ProtectedLayout on a computer', () => {
  it('uses one frame gap for the sidebar, the header and the page', () => {
    show({ dimensions: { sidebarWidth: 256, sidebarCollapsedWidth: 80, headerHeight: 64, contentMargin: 8 } });
    const at = (role: string) => {
      const { top, left, right, bottom } = screen.getByRole(role).style;
      return { top, left, right, bottom };
    };
    expect(at('complementary')).toEqual({ top: '8px', left: '8px', right: '', bottom: '8px' });
    expect(at('banner')).toEqual({ top: '8px', left: '272px', right: '8px', bottom: '' });
    expect(at('main')).toEqual({ top: '80px', left: '272px', right: '8px', bottom: '8px' });
  });

  it('marks the page somebody is on, and leads to another', () => {
    const { onNavigate } = show();
    expect(screen.getByRole('button', { name: 'Home' }).getAttribute('aria-current')).toBe('page');
    fireEvent.click(screen.getByRole('button', { name: 'System' }));
    expect(onNavigate).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Tenants' }));
    expect(onNavigate.mock.calls).toEqual([['/console/tenants', undefined]]);
  });

  it('opens the group of the page, also when the menu comes later or somebody goes there', () => {
    const { again } = show({ menuItems: [], currentPath: '/console/tenants' });
    again({ menuItems: MENU });
    expect(screen.getByRole('button', { name: 'Tenants' }).getAttribute('aria-current')).toBe('page');
    cleanup();

    const other = show();
    expect(screen.queryByRole('button', { name: 'Tenants' })).toBeNull();
    other.again({ currentPath: '/console/tenants/one' });
    expect(screen.getByRole('button', { name: 'Tenants' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'One tenant' })).toBeNull();
  });

  it('leaves the icons of the menu when somebody collapses it', async () => {
    show();
    fireEvent.mouseOver(screen.getByRole('button', { name: 'Collapse menu' }));
    expect((await screen.findByRole('tooltip')).textContent).toBe('Collapse menu');
    fireEvent.click(screen.getByRole('button', { name: 'Collapse menu' }));
    expect(screen.getByRole('complementary').style.width).toBe('80px');
    expect(screen.getByRole('button', { name: 'Home' })).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Expand menu' })).toBeTruthy();
  });

  it('says who is signed in, and signs out from a card with nothing else in it', () => {
    const { onLogout, onNavigate } = show();
    expect(screen.getByTestId('current-user-name').textContent).toBe('li.si');
    fireEvent.click(screen.getByRole('button', { name: /Open account menu/ }));
    const card = screen.getByRole('dialog', { name: 'li.si' });
    expect(within(card).getAllByRole('button').map((one) => one.textContent)).toEqual(['Logout']);
    fireEvent.click(within(card).getByRole('button', { name: 'Logout' }));
    expect([onLogout.mock.calls.length, onNavigate.mock.calls.length]).toEqual([1, 0]);
  });
});

describe('ProtectedLayout on a phone', () => {
  beforeEach(() => screenOf(390));

  it('gives the page the whole width, and keeps the menu away', () => {
    show();
    expect(screen.getByRole('main').style.left).toBe('8px');
    expect(screen.queryByRole('complementary')).toBeNull();
    expect(screen.queryByRole('button', { name: 'Home' })).toBeNull();
  });

  it('has the menu in a drawer with the name of the product, which an entry closes', async () => {
    const { onNavigate } = show({ branding: { appName: 'Brix' } });
    fireEvent.click(screen.getByRole('button', { name: 'Open menu' }));
    const drawer = screen.getByRole('dialog', { name: 'Brix' });
    await waitFor(() => expect(drawer.contains(document.activeElement)).toBe(true));
    fireEvent.click(within(drawer).getByRole('button', { name: 'Home' }));
    expect(onNavigate.mock.calls).toEqual([['/console', undefined]]);
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('closes the drawer with Escape and gives the focus back', async () => {
    show();
    const button = screen.getByRole('button', { name: 'Open menu' });
    act(() => button.focus());
    fireEvent.click(button);
    fireEvent.keyDown(screen.getByRole('dialog'), { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(document.activeElement).toBe(button);
  });
});
