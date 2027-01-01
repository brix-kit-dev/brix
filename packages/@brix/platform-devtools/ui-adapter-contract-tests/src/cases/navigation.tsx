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
/** @file What leads from one place to another: menus, tabs, breadcrumbs, pages, steps and panels that fold. */
import { act, fireEvent, screen, within } from '@testing-library/react';
import { expect, vi } from 'vitest';
import { choose, click, isShown, press, referred, settle, show, type ContractCase } from '../harness';

const MENU = [
  { key: 'home', label: 'Home', path: '/', icon: 'home', order: 1 },
  { key: 'members', label: 'Members', badge: 3, order: 2 },
  { key: 'settings', label: 'Settings', order: 3, children: [{ key: 'mail', label: 'Mail' }] },
  { key: 'secret', label: 'Secret', hidden: true },
  { key: 'locked', label: 'Locked', disabled: true },
];

/** The entry of a menu a user presses, whatever role the adapter gives it. */
function entry(label: string): HTMLElement {
  return screen.getByText(label).closest<HTMLElement>('[role="menuitem"], [role="button"], button, a, [tabindex]') ?? screen.getByText(label);
}

export const navigationCases: readonly ContractCase[] = [
  {
    name: 'Menu: gives the entry that is pressed, and none that is hidden or disabled',
    run: (ui) => {
      const select = vi.fn();
      show(ui, <ui.Menu items={MENU} selectedKey="home" onSelect={select} />);
      fireEvent.click(entry('Members'));
      expect(select.mock.calls.map(([key, item]) => [key, item.label])).toEqual([['members', 'Members']]);
      expect(screen.queryByText('Secret')).toBeNull();
      const locked = entry('Locked');
      expect(locked.getAttribute('aria-disabled') === 'true' || locked.matches(':disabled')).toBe(true);
      fireEvent.click(locked);
      expect(select).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Menu: tells a screen reader where the user is',
    run: (ui) => {
      show(ui, <ui.Menu items={MENU} selectedKey="members" />);
      const current = [...document.querySelectorAll('[aria-current], [aria-selected="true"]')].filter((one) => one.getAttribute('aria-current') !== 'false');
      expect(current.length).toBe(1);
      expect(current[0]?.textContent).toContain('Members');
    },
  },
  {
    name: 'Menu: every entry is reached and pressed with the keyboard',
    run: (ui) => {
      const select = vi.fn();
      show(ui, <ui.Menu items={MENU} selectedKey="home" onSelect={select} />);
      const members = entry('Members');
      act(() => members.focus());
      expect(document.activeElement).toBe(members);
      press('Enter');
      if (['BUTTON', 'A'].includes(members.tagName)) {
        fireEvent.click(members);
      }
      expect(select).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Menu: opens and closes a group and tells whether it is open',
    run: async (ui) => {
      const expand = vi.fn();
      show(ui, <ui.Menu items={MENU} onExpand={expand} />);
      expect(isShown(screen.queryByText('Mail'))).toBe(false);
      expect(entry('Settings').getAttribute('aria-expanded')).toBe('false');
      fireEvent.click(entry('Settings'));
      await settle(400);
      expect(expand.mock.calls).toEqual([[['settings']]]);
      expect(isShown(screen.queryByText('Mail'))).toBe(true);
      expect(entry('Settings').getAttribute('aria-expanded')).toBe('true');
    },
  },
  {
    name: 'Menu: an entry has its name also when only the icons show',
    run: (ui) => {
      show(ui, <ui.Menu items={[MENU[0] as (typeof MENU)[number]]} collapsed />);
      const named = [...document.querySelectorAll('[aria-label="Home"], [title="Home"]')];
      expect(named.length + screen.queryAllByText('Home').length).toBeGreaterThan(0);
    },
  },
  {
    name: 'MenuItem: is pressed once by a click, and not while it is disabled',
    run: (ui) => {
      const pressed = vi.fn();
      show(ui, <ul><ui.MenuItem item={{ key: 'a', label: 'Home' }} onClick={pressed} /><ui.MenuItem item={{ key: 'b', label: 'Locked', disabled: true }} onClick={pressed} /></ul>);
      fireEvent.click(entry('Home'));
      fireEvent.click(entry('Locked'));
      expect(pressed).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Tabs: show one panel, which is named by its tab, also beside other tabs',
    run: (ui) => {
      const change = vi.fn();
      const items = [{ key: 'a', label: 'Details', children: 'One' }, { key: 'b', label: 'Members', children: 'Two' }, { key: 'c', label: 'Locked', disabled: true }];
      show(ui, <><ui.Tabs items={items} onChange={change} /><ui.Tabs items={items} /></>);
      const [first] = screen.getAllByRole('tablist');
      const members = within(first as HTMLElement).getByRole('tab', { name: 'Members' });
      fireEvent.click(members);
      expect(change.mock.calls).toEqual([['b']]);
      expect(members.getAttribute('aria-selected')).toBe('true');
      const panel = referred(members, 'aria-controls');
      expect(panel?.textContent).toBe('Two');
      expect(panel && referred(panel, 'aria-labelledby')).toBe(members);
      const locked = within(first as HTMLElement).getByRole<HTMLButtonElement>('tab', { name: 'Locked' });
      expect(locked.disabled || locked.getAttribute('aria-disabled') === 'true').toBe(true);
    },
  },
  {
    name: 'Tabs: show what the page says and tell each press',
    run: (ui) => {
      const [change, pressed] = [vi.fn(), vi.fn()];
      show(ui, <ui.Tabs activeKey="a" onChange={change} onTabClick={pressed} items={[{ key: 'a', label: 'Details' }, { key: 'b', label: 'Members' }]} />);
      fireEvent.click(screen.getByRole('tab', { name: 'Members' }));
      fireEvent.click(screen.getByRole('tab', { name: 'Details' }));
      expect(change.mock.calls).toEqual([['b']]);
      expect(pressed.mock.calls).toEqual([['b'], ['a']]);
      expect(screen.getByRole('tab', { name: 'Details' }).getAttribute('aria-selected')).toBe('true');
    },
  },
  {
    name: 'Tabs: the arrow keys lead to the next tab, and only one is in the order of the Tab key',
    run: (ui) => {
      show(ui, <ui.Tabs items={[{ key: 'a', label: 'Details' }, { key: 'b', label: 'Members' }]} />);
      const [details, members] = screen.getAllByRole('tab');
      expect([details?.tabIndex, members?.tabIndex]).toEqual([0, -1]);
      act(() => details?.focus());
      press('ArrowRight');
      expect(document.activeElement).toBe(members);
    },
  },
  {
    name: 'Tabs: takes TabPane components as its content',
    run: (ui) => {
      show(ui, <ui.Tabs defaultActiveKey="b"><ui.TabPane key="a" tab="Details">One</ui.TabPane><ui.TabPane key="b" tab="Members">Two</ui.TabPane></ui.Tabs>);
      expect(screen.getAllByRole('tab').map((tab) => tab.textContent)).toEqual(['Details', 'Members']);
      expect(screen.getByRole('tabpanel').textContent).toBe('Two');
    },
  },
  {
    name: 'Tabs: has something on either side of its bar, or on one only',
    run: (ui) => {
      const items = [{ key: 'a', label: 'Details' }];
      const page = show(ui, <ui.Tabs items={items} tabBarExtraContent={<button type="button">Help</button>} />);
      expect(screen.getAllByRole('button', { name: 'Help' }).length).toBe(1);
      page.rerender(<ui.Tabs items={items} tabBarExtraContent={{ left: <button type="button">Help</button> }} />);
      expect(screen.getAllByRole('button', { name: 'Help' }).length).toBe(1);
    },
  },
  {
    name: 'Tabs: one that can be edited adds and removes by named buttons',
    run: (ui) => {
      const edit = vi.fn();
      show(ui, <ui.Tabs type="editable-card" onEdit={edit} items={[{ key: 'a', label: 'Details', closable: true }]} />);
      click(screen.getByRole('button', { name: /(close|remove)/i }));
      click(screen.getByRole('button', { name: /add/i }));
      expect(edit.mock.calls.map(([, action]) => action)).toEqual(['remove', 'add']);
      expect(edit.mock.calls[0]?.[0]).toBe('a');
    },
  },
  {
    name: 'Tabs: another one opens when the one that was open is closed',
    run: (ui) => {
      const tabs = (...keys: string[]) => <ui.Tabs items={keys.map((key) => ({ key, label: key, children: `Panel of ${key}` }))} />;
      const page = show(ui, tabs('One', 'Two'));
      click(screen.getByRole('tab', { name: 'Two' }));
      page.rerender(tabs('One'));
      expect(screen.getByRole('tab', { selected: true }).textContent).toBe('One');
      expect(isShown(screen.getByText('Panel of One'))).toBe(true);
    },
  },
  {
    name: 'Breadcrumb: shows the way as links, and where the user is',
    run: (ui) => {
      const home = vi.fn();
      show(ui, <ui.Breadcrumb items={[{ label: 'Home', onClick: home }, { label: 'Tenants', href: '/tenants' }, { label: 'Acme' }]} />);
      expect(screen.getByRole('navigation')).toBeTruthy();
      fireEvent.click(screen.getByText('Home'));
      expect(home).toHaveBeenCalledTimes(1);
      expect(screen.getByRole('link', { name: 'Tenants' }).getAttribute('href')).toBe('/tenants');
      expect(screen.getByText('Acme').closest('[aria-current="page"]')).not.toBeNull();
    },
  },
  {
    name: 'Pagination: leads to a page, and tells which one this is',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Pagination current={2} total={50} onChange={change} />);
      expect(screen.getByRole('navigation')).toBeTruthy();
      expect(document.querySelector('[aria-current]:not([aria-current="false"])')?.textContent).toBe('2');
      fireEvent.click(screen.getByRole('button', { name: /next/i }));
      fireEvent.click(screen.getByRole('button', { name: /previous/i }));
      fireEvent.click(screen.getByText('5'));
      expect(change.mock.calls).toEqual([[3], [1], [5]]);
    },
  },
  {
    name: 'Pagination: ends where there is nothing more, and is quiet when it is disabled',
    run: (ui) => {
      const change = vi.fn();
      const page = show(ui, <ui.Pagination current={5} total={50} onChange={change} />);
      expect(screen.getByRole<HTMLButtonElement>('button', { name: /next/i }).disabled).toBe(true);
      page.rerender(<ui.Pagination current={2} total={50} disabled onChange={change} />);
      screen.getAllByRole('button').forEach((button) => fireEvent.click(button));
      expect(change).not.toHaveBeenCalled();
      page.rerender(<ui.Pagination current={1} total={5} hideOnSinglePage onChange={change} />);
      expect(screen.queryAllByRole('button')).toEqual([]);
    },
  },
  {
    name: 'Pagination: shows the range and changes the size of a page',
    run: (ui) => {
      const size = vi.fn();
      show(ui, <ui.Pagination current={2} total={45} pageSize={20} showSizeChanger showTotal={(total, [from, to]) => `${from}-${to} of ${total}`} onChange={vi.fn()} onPageSizeChange={size} />);
      expect(screen.getByText('21-40 of 45')).toBeTruthy();
      const select = screen.getByRole('combobox');
      const label = select instanceof HTMLSelectElement
        ? [...select.options].find((option) => option.value === '50')?.textContent ?? ''
        : null;
      if (label !== null) {
        choose(select, label);
      } else {
        fireEvent.mouseDown(select);
        click(screen.getByRole('option', { name: /50/ }));
      }
      expect(size.mock.calls).toEqual([[50]]);
    },
  },
  {
    name: 'Steps: tells which step this is, and leads to another when it may',
    run: (ui) => {
      const change = vi.fn();
      const items = [{ title: 'Name' }, { title: 'Owner', description: 'Who it belongs to' }, { title: 'Done' }];
      const page = show(ui, <ui.Steps current={1} items={items} />);
      expect(screen.getByText('Who it belongs to')).toBeTruthy();
      expect(document.querySelector('[aria-current="step"]')?.textContent ?? '').toContain('Owner');
      page.rerender(<ui.Steps current={1} items={items} onChange={change} />);
      fireEvent.click(screen.getByText('Name'));
      expect(change.mock.calls).toEqual([[0]]);
    },
  },
  {
    name: 'Collapse: a panel opens and closes, and tells whether it is open',
    run: async (ui) => {
      const change = vi.fn();
      show(ui, <ui.Collapse onChange={change} items={[{ key: 'a', label: 'Details', children: 'One' }, { key: 'b', label: 'Locked', children: 'Two', disabled: true }]} />);
      const details = screen.getByRole('button', { name: /Details/ });
      expect(details.getAttribute('aria-expanded')).toBe('false');
      expect(isShown(screen.queryByText('One'))).toBe(false);
      fireEvent.click(details);
      await settle(400);
      expect(change.mock.calls).toEqual([[['a']]]);
      expect(details.getAttribute('aria-expanded')).toBe('true');
      expect(isShown(screen.queryByText('One'))).toBe(true);
      const locked = screen.getByRole<HTMLButtonElement>('button', { name: /Locked/ });
      expect(locked.disabled || locked.getAttribute('aria-disabled') === 'true').toBe(true);
    },
  },
  {
    name: 'Collapse: as an accordion has one panel open at most',
    run: async (ui) => {
      const change = vi.fn();
      show(ui, <ui.Collapse accordion defaultActiveKey="a" onChange={change} items={[{ key: 'a', label: 'Details', children: 'One' }, { key: 'b', label: 'Members', children: 'Two' }]} />);
      fireEvent.click(screen.getByRole('button', { name: /Members/ }));
      await settle(400);
      expect(change.mock.calls).toEqual([['b']]);
      expect(screen.getAllByRole('button').map((one) => one.getAttribute('aria-expanded'))).toEqual(['false', 'true']);
    },
  },
  {
    name: 'Collapse: keeps the content of a closed panel, or lets it go when the page says so',
    run: async (ui) => {
      const collapse = (activeKey: string[], destroy: boolean) => (
        <ui.Collapse key={String(destroy)} activeKey={activeKey} destroyInactivePanel={destroy} items={[{ key: 'a', label: 'Details', children: <input aria-label="Name" /> }]} />
      );
      const page = show(ui, collapse(['a'], false));
      page.rerender(collapse([], false));
      await settle(400);
      expect(document.querySelectorAll('input').length).toBe(1);
      page.rerender(collapse(['a'], true));
      page.rerender(collapse([], true));
      await settle(400);
      expect(document.querySelectorAll('input').length).toBe(0);
    },
  },
  {
    name: 'Collapse: takes CollapsePanel components as its content',
    run: (ui) => {
      show(ui, <ui.Collapse defaultActiveKey="a"><ui.CollapsePanel key="a" header="Details">One</ui.CollapsePanel><ui.CollapsePanel key="b" header="Members">Two</ui.CollapsePanel></ui.Collapse>);
      expect(screen.getByRole('button', { name: /Details/ }).getAttribute('aria-expanded')).toBe('true');
      expect(screen.getByRole('button', { name: /Members/ }).getAttribute('aria-expanded')).toBe('false');
    },
  },
];
