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
/** @file What shows data and states: tables, lists, badges, progress, alerts, placeholders, headings, icons, tokens. */
import { act, fireEvent, screen } from '@testing-library/react';
import { expect, vi } from 'vitest';
import { click, isPartlyChecked, isShown, press, settle, show, type ContractCase } from '../harness';

const PEOPLE = [{ id: 1, name: 'Ana', size: 0 }, { id: 2, name: 'Rui', size: 7 }];
/** What a page writes: the contract's own type of `rowKey` takes no field name, as its rows are `unknown`. */
const byId = (row: unknown): number => (row as (typeof PEOPLE)[number]).id;
const COLUMNS = [
  { key: 'name', title: 'Name', dataIndex: 'name', sortable: true },
  { key: 'size', title: 'Size', dataIndex: 'size' },
];

/** The names in the manifests and pages of the platform's own plugins. */
const PLATFORM_ICONS = [
  'account_circle', 'admin_panel_settings', 'analytics', 'apartment', 'apps', 'arrowBack', 'arrow_forward',
  'business', 'check', 'check_circle', 'chevronDown', 'chevron_right', 'close', 'domain_add', 'edit', 'email',
  'expand_less', 'expand_more', 'file-search', 'home', 'link_off', 'lock', 'login', 'logout', 'mail', 'menu',
  'notifications', 'person', 'person_add', 'phone', 'receipt', 'search', 'security', 'setting', 'settings', 'shield',
  'user', 'users', 'verified_user', 'visibility', 'visibility_off', 'vpn_key',
];

export const displayCases: readonly ContractCase[] = [
  {
    name: 'Table: has its headers and each value, also a 0',
    run: (ui) => {
      show(ui, <ui.Table rowKey={byId} columns={COLUMNS} dataSource={PEOPLE} />);
      expect(screen.getAllByRole('columnheader').map((cell) => cell.textContent)).toEqual(['Name', 'Size']);
      expect(screen.getAllByRole('cell').map((cell) => cell.textContent)).toEqual(['Ana', '0', 'Rui', '7']);
    },
  },
  {
    name: 'Table: takes the name of a field as the key of its rows',
    run: (ui) => {
      const choose = vi.fn();
      show(ui, <ui.Table rowKey={'id' as never} columns={COLUMNS} dataSource={PEOPLE} rowSelection={{ selectedRowKeys: [], onChange: choose }} />);
      fireEvent.click(screen.getAllByRole('checkbox')[2] as HTMLElement);
      expect(choose.mock.calls).toEqual([[[2], [PEOPLE[1]]]]);
    },
  },
  {
    name: 'Table: draws a cell as the page says',
    run: (ui) => {
      const render = vi.fn((value: unknown) => <strong>{String(value)}</strong>);
      show(ui, <ui.Table rowKey={byId} columns={[{ key: 'name', title: 'Name', dataIndex: 'name', render }]} dataSource={PEOPLE} />);
      expect(screen.getByText('Ana').tagName).toBe('STRONG');
      expect(render).toHaveBeenCalledWith('Rui', PEOPLE[1], 1);
    },
  },
  {
    name: 'Table: sorts up, down and not at all, and tells a screen reader which',
    run: (ui) => {
      const sort = vi.fn();
      const table = (order: 'ascend' | 'descend' | null) => (
        <ui.Table rowKey={byId} columns={COLUMNS} dataSource={PEOPLE} sortState={{ columnKey: 'name', order }} onSort={sort} />
      );
      const page = show(ui, table(null));
      const header = () => screen.getByRole('columnheader', { name: /Name/ });
      const order = () => header().getAttribute('aria-sort') ?? 'none';
      for (const [now, next, told] of [[null, 'ascend', 'none'], ['ascend', 'descend', 'ascending'], ['descend', null, 'descending']] as const) {
        page.rerender(table(now));
        expect(order()).toBe(told);
        fireEvent.click(screen.getByRole('button', { name: /Name/ }));
        expect(sort).toHaveBeenLastCalledWith({ columnKey: 'name', order: next });
      }
      expect(screen.queryByRole('button', { name: /Size/ })).toBeNull();
    },
  },
  {
    name: 'Table: says that there is nothing, and only when it is not loading',
    run: (ui) => {
      const page = show(ui, <ui.Table rowKey={byId} columns={COLUMNS} dataSource={[]} emptyText="No members" />);
      expect(screen.getByText('No members')).toBeTruthy();
      page.rerender(<ui.Table rowKey={byId} columns={COLUMNS} dataSource={[]} emptyText="No members" loading />);
      expect(screen.queryByText('No members')).toBeNull();
      expect(document.querySelector('[role="progressbar"], [role="status"], [aria-busy="true"]')).not.toBeNull();
    },
  },
  {
    name: 'Table: chooses one row or all of them, which is not a click on the row',
    run: (ui) => {
      const [choose, open] = [vi.fn(), vi.fn()];
      show(ui, <ui.Table rowKey={byId} columns={COLUMNS} dataSource={PEOPLE} onRowClick={open} rowSelection={{ selectedRowKeys: [1], onChange: choose }} />);
      const [all, , second] = screen.getAllByRole<HTMLInputElement>('checkbox');
      fireEvent.click(second as HTMLElement);
      expect(choose).toHaveBeenLastCalledWith([1, 2], PEOPLE);
      fireEvent.click(all as HTMLElement);
      expect(choose).toHaveBeenLastCalledWith([1, 2], PEOPLE);
      expect(open).not.toHaveBeenCalled();
      fireEvent.click(screen.getByText('Rui'));
      expect(open.mock.calls).toEqual([[PEOPLE[1], 1]]);
    },
  },
  {
    name: 'Table: the box for all rows tells that only some are chosen',
    run: (ui) => {
      show(ui, <ui.Table rowKey={byId} columns={COLUMNS} dataSource={PEOPLE} rowSelection={{ selectedRowKeys: [1], onChange: vi.fn() }} />);
      expect(isPartlyChecked(screen.getAllByRole('checkbox')[0] as HTMLElement)).toBe(true);
    },
  },
  {
    name: 'Table: each box that chooses a row has a name',
    run: (ui) => {
      show(ui, <ui.Table rowKey={byId} columns={COLUMNS} dataSource={PEOPLE} rowSelection={{ selectedRowKeys: [], onChange: vi.fn() }} />);
      const boxes = screen.getAllByRole('checkbox');
      expect(boxes.filter((box) => !(box.getAttribute('aria-label') ?? box.getAttribute('aria-labelledby') ?? box.closest('label')?.textContent))).toEqual([]);
    },
  },
  {
    name: 'List: is a list of items, and one that can be pressed can be reached',
    run: (ui) => {
      const open = vi.fn();
      show(ui, <ui.List><ui.ListItem primary="Ana" secondary="Owner" /><ui.ListItem primary="Rui" onClick={open} /></ui.List>);
      expect(screen.getAllByRole('listitem').length).toBe(2);
      const rui = screen.getByRole('button', { name: /Rui/ });
      act(() => rui.focus());
      expect(document.activeElement).toBe(rui);
      fireEvent.click(rui);
      expect(open).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Badge: shows its count up to the highest, and a 0 only when asked for',
    run: (ui) => {
      const page = show(ui, <ui.Badge count={100}><span>Inbox</span></ui.Badge>);
      expect(screen.getByText('99+')).toBeTruthy();
      page.rerender(<ui.Badge count={0}><span>Inbox</span></ui.Badge>);
      expect(isShown(screen.queryByText('0'))).toBe(false);
      page.rerender(<ui.Badge count={0} showZero><span>Inbox</span></ui.Badge>);
      expect(isShown(screen.getByText('0'))).toBe(true);
      expect(screen.getByText('Inbox')).toBeTruthy();
    },
  },
  {
    name: 'Avatar: is its picture, and its letters when there is none',
    run: (ui) => {
      const page = show(ui, <ui.Avatar src="/ana.png" alt="Ana Silva" />);
      expect(screen.getByRole<HTMLImageElement>('img', { name: 'Ana Silva' }).getAttribute('src')).toBe('/ana.png');
      page.rerender(<ui.Avatar>AS</ui.Avatar>);
      expect(screen.getByText('AS')).toBeTruthy();
    },
  },
  {
    name: 'Avatar: shows its fallback when the picture does not load',
    run: async (ui) => {
      // An adapter may load the picture itself before it shows it, and jsdom loads none.
      const Failing = function (this: HTMLImageElement) {
        const image = document.createElement('img');
        setTimeout(() => image.dispatchEvent(new Event('error')));
        return image;
      };
      vi.stubGlobal('Image', Failing);
      show(ui, <ui.Avatar src="/gone.png" alt="Ana Silva" fallback="AS" />);
      fireEvent.error(screen.getByRole('img', { name: 'Ana Silva' }));
      await settle(10);
      expect(screen.getByText('AS')).toBeTruthy();
    },
  },
  {
    name: 'Card: has its title, its actions and its footer, and can be pressed',
    run: (ui) => {
      const open = vi.fn();
      show(ui, <ui.Card title="Tenant" subtitle="Active" headerActions={<button type="button">Edit</button>} footer="Since 2026" onClick={open}>Content</ui.Card>);
      for (const text of ['Tenant', 'Active', 'Edit', 'Since 2026', 'Content']) {
        expect(screen.getByText(text)).toBeTruthy();
      }
      fireEvent.click(screen.getByText('Content'));
      expect(open).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Alert: an error is read out at once, and its close button has a name',
    run: (ui) => {
      const close = vi.fn();
      show(ui, <ui.Alert severity="error" title="Not saved" closable onClose={close} action={<button type="button">Again</button>}>Try again</ui.Alert>);
      expect(screen.getByRole('alert').textContent).toContain('Try again');
      expect(screen.getByRole('button', { name: 'Again' })).toBeTruthy();
      click(screen.getByRole('button', { name: /close/i }));
      expect(close).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Alert: has no close button and no icon unless the page wants them',
    run: (ui) => {
      const page = show(ui, <ui.Alert>Saved</ui.Alert>);
      expect(screen.queryByRole('button')).toBeNull();
      const parts = () => page.container.querySelectorAll('*').length;
      const withIcon = parts();
      page.rerender(<ui.Alert icon={false}>Saved</ui.Alert>);
      expect(parts()).toBeLessThan(withIcon);
    },
  },
  {
    name: 'Spin: says that something loads, and shows its content when it is done',
    run: (ui) => {
      const page = show(ui, <ui.Spin tip="Loading"><p>Members</p></ui.Spin>);
      expect(screen.getByText('Loading')).toBeTruthy();
      expect(document.querySelector('[role="progressbar"], [role="status"], [aria-busy="true"]')).not.toBeNull();
      page.rerender(<ui.Spin spinning={false} tip="Loading"><p>Members</p></ui.Spin>);
      expect(screen.getByText('Members')).toBeTruthy();
      expect(screen.queryByText('Loading')).toBeNull();
      expect(document.querySelector('[role="progressbar"], [role="status"], [aria-busy="true"]')).toBeNull();
    },
  },
  {
    name: 'Spin: waits for its delay before it shows',
    run: async (ui) => {
      show(ui, <ui.Spin delay={400} tip="Loading" />);
      await settle(10);
      expect(screen.queryByText('Loading')).toBeNull();
      await settle(450);
      expect(screen.getByText('Loading')).toBeTruthy();
    },
  },
  {
    name: 'Progress: tells how far it is, drawn as a line or as a circle',
    run: (ui) => {
      const page = show(ui, <ui.Progress percent={40} />);
      for (const type of ['line', 'circle', 'dashboard'] as const) {
        page.rerender(<ui.Progress type={type} percent={40} />);
        expect(screen.getByRole('progressbar').getAttribute('aria-valuenow')).toBe('40');
        expect(screen.getByText('40%')).toBeTruthy();
      }
      page.rerender(<ui.Progress percent={40} format={(percent) => `${percent} of 100`} />);
      expect(screen.getByText('40 of 100')).toBeTruthy();
    },
  },
  {
    name: 'Skeleton: gives way to the content once it has loaded',
    run: (ui) => {
      const page = show(ui, <ui.Skeleton variant="paragraph" rows={3}><p>Members</p></ui.Skeleton>);
      expect(screen.queryByText('Members')).toBeNull();
      page.rerender(<ui.Skeleton variant="paragraph" rows={3} loading={false}><p>Members</p></ui.Skeleton>);
      expect(screen.getByText('Members')).toBeTruthy();
    },
  },
  {
    name: 'Typography: a heading is one of its level, and the page may choose another element',
    run: (ui) => {
      show(ui, <><ui.Typography variant="h1">Tenants</ui.Typography><ui.Typography variant="h2" component="p">Members</ui.Typography><ui.Typography variant="body1" id="note">Note</ui.Typography></>);
      expect(screen.getAllByRole('heading').map((one) => one.textContent)).toEqual(['Tenants']);
      expect(screen.getByRole('heading', { level: 1 })).toBeTruthy();
      expect(screen.getByText('Members').tagName).toBe('P');
      expect(screen.getByText('Note').id).toBe('note');
    },
  },
  {
    name: 'Box: is the element the page asks for, with its role, id and name',
    run: (ui) => {
      const pressed = vi.fn();
      show(ui, <ui.Box component="section" id="members" aria-label="Members" onClick={pressed}>Content</ui.Box>);
      const box = screen.getByRole('region', { name: 'Members' });
      expect([box.tagName, box.id]).toEqual(['SECTION', 'members']);
      fireEvent.click(box);
      expect(pressed).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Paper: is the element the page asks for, with its id',
    run: (ui) => {
      show(ui, <ui.Paper component="article" id="tenant">Content</ui.Paper>);
      expect(screen.getByRole('article').id).toBe('tenant');
    },
  },
  {
    name: 'Stack: lays its content out one below the other, or as the page says',
    run: (ui) => {
      const page = show(ui, <ui.Stack data-testid="stack">One</ui.Stack>);
      const style = () => getComputedStyle(screen.getByTestId('stack'));
      expect([style().display, style().flexDirection]).toEqual(['flex', 'column']);
      page.rerender(<ui.Stack data-testid="stack" direction="row" spacing={12} align="center" justify="flex-end" wrap="wrap">One</ui.Stack>);
      expect([style().flexDirection, style().gap, style().alignItems, style().justifyContent, style().flexWrap])
        .toEqual(['row', '12px', 'center', 'flex-end', 'wrap']);
    },
  },
  {
    name: 'Stack: draws a line between its content, not after it',
    run: (ui) => {
      show(ui, <ui.Stack divider data-testid="stack"><span>One</span><span>Two</span><span>Three</span></ui.Stack>);
      const children = [...screen.getByTestId('stack').children];
      expect(children.length).toBe(5);
      expect(children.map((child) => child.textContent)).toEqual(['One', '', 'Two', '', 'Three']);
    },
  },
  {
    name: 'Divider: is a separator and shows the text in it',
    run: (ui) => {
      const page = show(ui, <ui.Divider />);
      expect(screen.getByRole('separator')).toBeTruthy();
      page.rerender(<ui.Divider>or</ui.Divider>);
      expect(screen.getByText('or')).toBeTruthy();
    },
  },
  {
    name: 'Empty: says what there is none of, and what to do about it',
    run: (ui) => {
      show(ui, <ui.Empty description="No tenants"><button type="button">Create one</button></ui.Empty>);
      expect(screen.getByText('No tenants')).toBeTruthy();
      expect(screen.getByRole('button', { name: 'Create one' })).toBeTruthy();
    },
  },
  {
    name: 'Icon: has a name for a screen reader only when the page gives one',
    run: (ui) => {
      const page = show(ui, <ui.Icon name="search" aria-label="Search" />);
      expect(screen.getByRole('img', { name: 'Search' })).toBeTruthy();
      page.rerender(<ui.Icon name="search" />);
      expect(screen.queryByRole('img')).toBeNull();
      expect(isShown(document.querySelector('svg'))).toBe(false);
    },
  },
  {
    name: 'Icon: has a picture of its own for each name that the platform uses',
    run: (ui) => {
      vi.spyOn(console, 'warn').mockImplementation(() => undefined);
      const page = show(ui, <ui.Icon name="no-such-icon" />);
      const picture = () => page.container.querySelector('svg')?.innerHTML;
      const unknown = picture();
      const missing = PLATFORM_ICONS.filter((name) => {
        page.rerender(<ui.Icon name={name} />);
        return picture() === undefined || picture() === unknown;
      });
      expect(missing).toEqual([]);
    },
  },
  {
    name: 'Icon: an unknown name breaks nothing',
    run: (ui) => {
      vi.spyOn(console, 'warn').mockImplementation(() => undefined);
      show(ui, <p>Before<ui.Icon name="no-such-icon" />after</p>);
      expect(screen.getByText(/Before/).textContent).toContain('after');
    },
  },
  {
    name: 'ErrorBoundary: shows the fallback, tells the page, and tries again',
    run: (ui) => {
      vi.spyOn(console, 'error').mockImplementation(() => undefined);
      const failed = vi.fn();
      let broken = true;
      const Content = () => {
        if (broken) {
          throw new Error('no data');
        }
        return <p>Members</p>;
      };
      const Fallback = ({ error, reset }: { error: Error; reset(): void }) => <button type="button" onClick={reset}>{`Again: ${error.message}`}</button>;
      const boundary = (key: number) => <ui.ErrorBoundary fallback={Fallback} onError={failed} resetKeys={[key]}><Content /></ui.ErrorBoundary>;
      const page = show(ui, boundary(1));
      expect(failed).toHaveBeenCalledTimes(1);
      broken = false;
      fireEvent.click(screen.getByRole('button', { name: 'Again: no data' }));
      expect(screen.getByText('Members')).toBeTruthy();
      broken = true;
      page.rerender(boundary(1));
      expect(screen.getByRole('button', { name: 'Again: no data' })).toBeTruthy();
      broken = false;
      page.rerender(boundary(2));
      expect(screen.getByText('Members')).toBeTruthy();
    },
  },
  {
    name: 'ThemeProvider: follows when the host changes the theme',
    run: (ui) => {
      const background = () => ui.getThemeTokens().background;
      const page = show(ui, <ui.ThemeProvider theme="light">Content</ui.ThemeProvider>);
      const light = background();
      page.rerender(<ui.ThemeProvider theme="dark">Content</ui.ThemeProvider>);
      const dark = background();
      expect(dark).not.toBe(light);
      page.rerender(<ui.ThemeProvider theme="light">Content</ui.ThemeProvider>);
      expect(background()).toBe(light);
    },
  },
  {
    name: 'getThemeTokens: gives every token a value',
    run: (ui) => {
      const tokens = Object.entries(ui.getThemeTokens());
      expect(tokens.length).toBeGreaterThan(20);
      expect(tokens.filter(([, value]) => value === undefined || value === null || value === '')).toEqual([]);
    },
  },
  {
    name: 'Card: one that can be pressed can be pressed with the keyboard',
    run: (ui) => {
      const open = vi.fn();
      show(ui, <ui.Card title="Tenant" onClick={open}>Content</ui.Card>);
      const card = screen.getByRole('button', { name: /Tenant/ });
      act(() => card.focus());
      press('Enter');
      if (card.tagName === 'BUTTON') {
        fireEvent.click(card);
      }
      expect(open).toHaveBeenCalledTimes(1);
    },
  },
];
