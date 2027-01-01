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
 * @file Every component of the contract, drawn once: it renders, takes its test id, class name and style, and a screen
 *       reader's checks (axe) find nothing wrong with it.
 */
import type { UIAdapter } from '@brix-sdk/runtime-sdk-api-web';
import { screen } from '@testing-library/react';
import axe from 'axe-core';
import type { ComponentType, ReactElement } from 'react';
import { expect } from 'vitest';
import { click, settle, show, tabTo, type ContractCase } from './harness';

/** The members of the contract that are components; what is left is `message` and `getThemeTokens`. */
type Member = {
  [K in keyof UIAdapter]: UIAdapter[K] extends ComponentType<infer _Props> ? K : never;
}[keyof UIAdapter] | 'Form';

type PropsOf<K extends Member> = UIAdapter[K] extends ComponentType<infer P> ? P
  : UIAdapter[K] extends (props: infer P) => unknown ? P : never;

type Taking<Prop extends string> = { [K in Member]: Prop extends keyof PropsOf<K> ? K : never }[Member];

type Marks = Partial<{ 'data-testid': string; className: string; style: { marginTop: number } }>;

interface Specimen {
  /** The component, as a page would write it. */
  draw(ui: UIAdapter, marks: Marks): ReactElement;
  /** What a user does first, for a component that shows itself only then. */
  open?(): void;
}

/** The contract leaves open whether an entry is one of a menu or of a list; what is around it has to be the same. */
function asItsEntries(list: HTMLUListElement | null): void {
  if (list?.querySelector('[role="menuitem"]')) {
    list.setAttribute('role', 'menu');
  }
}

/** A new member of the contract without a specimen does not compile. */
const SPECIMENS: { readonly [K in Member]: Specimen } = {
  Alert: { draw: (ui, marks) => <ui.Alert {...marks} severity="warning" title="Check it" closable>Not saved</ui.Alert> },
  Avatar: { draw: (ui, marks) => <ui.Avatar {...marks} alt="Ana Silva">AS</ui.Avatar> },
  Badge: { draw: (ui, marks) => <ui.Badge {...marks} count={5}><span>Inbox</span></ui.Badge> },
  Box: { draw: (ui, marks) => <ui.Box {...marks}>Content</ui.Box> },
  Breadcrumb: {
    draw: (ui, marks) => <ui.Breadcrumb {...marks} items={[{ label: 'Home', href: '/' }, { label: 'Tenants' }]} />,
  },
  Button: { draw: (ui, marks) => <ui.Button {...marks}>Save</ui.Button> },
  Card: { draw: (ui, marks) => <ui.Card {...marks} title="Tenant">Content</ui.Card> },
  Checkbox: { draw: (ui, marks) => <ui.Checkbox {...marks}>Active</ui.Checkbox> },
  Collapse: {
    draw: (ui, marks) => (
      <ui.Collapse {...marks} defaultActiveKey="a" items={[{ key: 'a', label: 'Details', children: 'Content' }]} />
    ),
  },
  CollapsePanel: {
    draw: (ui, marks) => (
      <ui.Collapse defaultActiveKey="a">
        <ui.CollapsePanel {...marks} key="a" header="Details">Content</ui.CollapsePanel>
      </ui.Collapse>
    ),
  },
  Divider: { draw: (ui, marks) => <ui.Divider {...marks} /> },
  Drawer: { draw: (ui, marks) => <ui.Drawer {...marks} open title="Filter" onClose={() => undefined}>Content</ui.Drawer> },
  Empty: { draw: (ui, marks) => <ui.Empty {...marks} description="No tenants" /> },
  ErrorBoundary: { draw: (ui) => <ui.ErrorBoundary fallback="Broken"><p>Content</p></ui.ErrorBoundary> },
  Form: { draw: (ui, marks) => <ui.Form {...marks}><ui.Input label="Name" /></ui.Form> },
  FormItem: { draw: (ui, marks) => <ui.FormItem {...marks} label="Name"><ui.Input /></ui.FormItem> },
  Icon: { draw: (ui, marks) => <ui.Icon {...marks} name="search" aria-label="Search" /> },
  Input: { draw: (ui, marks) => <ui.Input {...marks} label="Name" helperText="As in the contract" /> },
  List: { draw: (ui, marks) => <ui.List {...marks}><ui.ListItem primary="Ana" /></ui.List> },
  ListItem: { draw: (ui, marks) => <ui.List><ui.ListItem {...marks} primary="Ana" secondary="Owner" /></ui.List> },
  Menu: {
    draw: (ui, marks) => (
      <ui.Menu {...marks} selectedKey="home" items={[{ key: 'home', label: 'Home' }, { key: 'members', label: 'Members' }]} />
    ),
  },
  MenuItem: {
    draw: (ui, marks) => <ul ref={asItsEntries}><ui.MenuItem {...marks} item={{ key: 'home', label: 'Home' }} /></ul>,
  },
  Modal: { draw: (ui, marks) => <ui.Modal {...marks} open title="Create" onClose={() => undefined}>Content</ui.Modal> },
  Pagination: {
    draw: (ui, marks) => <ui.Pagination {...marks} current={2} total={50} showSizeChanger onChange={() => undefined} />,
  },
  Paper: { draw: (ui, marks) => <ui.Paper {...marks}>Content</ui.Paper> },
  Popconfirm: {
    draw: (ui, marks) => <ui.Popconfirm {...marks} title="Delete it?"><button type="button">Delete</button></ui.Popconfirm>,
    open: () => click(screen.getByRole('button', { name: 'Delete' })),
  },
  Popover: {
    draw: (ui, marks) => (
      <ui.Popover {...marks} trigger="click" title="Status" content="All is well"><button type="button">More</button></ui.Popover>
    ),
    open: () => click(screen.getByRole('button', { name: 'More' })),
  },
  Progress: { draw: (ui, marks) => <ui.Progress {...marks} percent={40} /> },
  Radio: { draw: (ui, marks) => <ui.Radio {...marks} value="a">First</ui.Radio> },
  RadioGroup: {
    draw: (ui, marks) => <ui.RadioGroup {...marks} options={[{ value: 'a', label: 'First' }, { value: 'b', label: 'Second' }]} />,
  },
  Select: { draw: (ui, marks) => <ui.Select {...marks} label="Role" value="a" options={[{ value: 'a', label: 'Owner' }]} /> },
  Skeleton: { draw: (ui, marks) => <ui.Skeleton {...marks} /> },
  Spin: { draw: (ui, marks) => <ui.Spin {...marks} tip="Loading" /> },
  Stack: { draw: (ui, marks) => <ui.Stack {...marks}><span>One</span><span>Two</span></ui.Stack> },
  Steps: { draw: (ui, marks) => <ui.Steps {...marks} current={1} items={[{ title: 'Name' }, { title: 'Owner' }]} /> },
  Switch: { draw: (ui, marks) => <label>Active<ui.Switch {...marks} /></label> },
  TabPane: {
    draw: (ui, marks) => <ui.Tabs><ui.TabPane {...marks} key="a" tab="Details">Content</ui.TabPane></ui.Tabs>,
  },
  Table: {
    draw: (ui, marks) => (
      <ui.Table {...marks} rowKey={() => 1} columns={[{ key: 'name', title: 'Name', dataIndex: 'name' }]} dataSource={[{ id: 1, name: 'Ana' }]} />
    ),
  },
  Tabs: { draw: (ui, marks) => <ui.Tabs {...marks} items={[{ key: 'a', label: 'Details', children: 'Content' }]} /> },
  Tag: { draw: (ui, marks) => <ui.Tag {...marks} closable>Active</ui.Tag> },
  ThemeProvider: { draw: (ui) => <ui.ThemeProvider theme="dark"><p>Content</p></ui.ThemeProvider> },
  Tooltip: {
    draw: (ui, marks) => <ui.Tooltip {...marks} title="Save changes" enterDelay={0}><button type="button">Save</button></ui.Tooltip>,
    open: () => tabTo(screen.getByRole('button', { name: 'Save' })),
  },
  Typography: { draw: (ui, marks) => <ui.Typography {...marks} variant="h2">Members</ui.Typography> },
};

/** Exactly the members whose props have the mark, so that none is left out when the contract changes. */
const TAKES_TEST_ID: { readonly [K in Taking<'data-testid'>]: true } = {
  Alert: true, Box: true, Breadcrumb: true, Button: true, Checkbox: true, Collapse: true, Drawer: true, Empty: true,
  Form: true, FormItem: true, Input: true, List: true, ListItem: true, Modal: true, Pagination: true, Paper: true,
  Popover: true, Progress: true, Radio: true, RadioGroup: true, Select: true, Skeleton: true, Spin: true, Stack: true,
  Switch: true, Table: true, Tabs: true, Tag: true, Typography: true,
};

const TAKES_CLASS_AND_STYLE: { readonly [K in Taking<'className'> & Taking<'style'>]: true } = {
  Alert: true, Avatar: true, Badge: true, Box: true, Breadcrumb: true, Button: true, Card: true, Checkbox: true,
  Collapse: true, CollapsePanel: true, Divider: true, Drawer: true, Empty: true, Form: true, FormItem: true, Icon: true,
  Input: true, List: true, ListItem: true, Menu: true, MenuItem: true, Modal: true, Pagination: true, Paper: true,
  Popconfirm: true, Popover: true, Progress: true, Radio: true, RadioGroup: true, Select: true, Skeleton: true,
  Spin: true, Stack: true, Steps: true, Switch: true, TabPane: true, Table: true, Tabs: true, Tag: true, Tooltip: true,
  Typography: true,
};

/** Of a whole page, or only to be judged where there is a layout: neither says anything about one component in jsdom. */
const NOT_OF_A_COMPONENT = ['color-contrast', 'region', 'page-has-heading-one', 'landmark-one-main'];

async function draw(ui: UIAdapter, member: Member, marks: Marks): Promise<void> {
  const specimen = SPECIMENS[member];
  show(ui, specimen.draw(ui, marks));
  specimen.open?.();
  await settle();
}

export function componentCases(): ContractCase[] {
  const members = Object.keys(SPECIMENS) as Member[];
  return members.flatMap((member) => {
    const cases: ContractCase[] = [{
      name: `${member}: a screen reader's checks find nothing wrong`,
      run: async (ui) => {
        await draw(ui, member, {});
        const { violations } = await axe.run(document.body, {
          rules: Object.fromEntries(NOT_OF_A_COMPONENT.map((rule) => [rule, { enabled: false }])),
        });
        // A test page has no layout: axe gives up halfway and leaves its own rule behind, for every later case too.
        document.querySelectorAll('style').forEach((one) => one.textContent === '* { pointer-events: all }' && one.remove());
        expect(violations.map(({ id, nodes }) => `${id}: ${nodes.map((node) => node.html.slice(0, 120)).join(' | ')}`).join('\n')).toBe('');
      },
    }];
    if (member in TAKES_TEST_ID) {
      cases.push({
        name: `${member}: its test id is on one element`,
        run: async (ui) => {
          await draw(ui, member, { 'data-testid': 'specimen' });
          expect(document.querySelectorAll('[data-testid="specimen"]').length).toBe(1);
        },
      });
    }
    if (member in TAKES_CLASS_AND_STYLE) {
      cases.push({
        name: `${member}: takes a class name and a style`,
        run: async (ui) => {
          // A number is so many pixels, as everywhere in React, and not a library's own unit.
          await draw(ui, member, { className: 'specimen', style: { marginTop: 7 } });
          expect(document.querySelectorAll('.specimen').length).toBe(1);
          const styled = [...document.body.querySelectorAll('*')].filter((one) => getComputedStyle(one).marginTop === '7px');
          expect(styled.length).toBeGreaterThan(0);
        },
      });
    }
    return cases;
  });
}

