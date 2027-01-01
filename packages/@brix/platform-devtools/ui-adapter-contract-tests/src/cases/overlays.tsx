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
/** @file What lies over the page: dialogs, drawers, popovers, tooltips and messages. */
import type { UIAdapter } from '@brix-sdk/runtime-sdk-api-web';
import { act, fireEvent, screen, within } from '@testing-library/react';
import { useState, type ReactNode } from 'react';
import { expect, vi } from 'vitest';
import { click, description, dragOut, goes, isShown, press, referred, settle, show, takesPress, tabTo, type ContractCase } from '../harness';

/** Long enough for the library's own animation of opening and closing. */
const ANIMATION = 400;

interface Overlay {
  readonly member: 'Modal' | 'Drawer';
  draw(ui: UIAdapter, props: { open: boolean; title: string; onClose(): void; escape?: boolean; mask?: boolean }, content: ReactNode): ReactNode;
}

const OVERLAYS: readonly Overlay[] = [
  {
    member: 'Modal',
    draw: (ui, { open, title, onClose, escape, mask }, content) => (
      <ui.Modal open={open} title={title} onClose={onClose} closeOnEscape={escape} closeOnOverlayClick={mask}>{content}</ui.Modal>
    ),
  },
  {
    member: 'Drawer',
    draw: (ui, { open, title, onClose, escape, mask }, content) => (
      <ui.Drawer open={open} title={title} onClose={onClose} keyboard={escape} maskClosable={mask}>{content}</ui.Drawer>
    ),
  },
];

function dialog(name: string): HTMLElement {
  return screen.getByRole('dialog', { name });
}

/** What holds the dialog and covers the page: a press on it is a press beside the dialog. */
function beside(name: string): HTMLElement {
  let current = dialog(name);
  while (current.parentElement && current.parentElement !== document.body) {
    const cover = [...current.parentElement.children].find((one) => one !== current && !one.hasAttribute('tabindex'));
    if (cover instanceof HTMLElement && cover.childElementCount === 0) {
      return cover;
    }
    current = current.parentElement;
  }
  return current;
}

/** Presses beside the dialog, on whichever element the adapter listens. */
function pressBeside(name: string): void {
  const around = dialog(name).parentElement;
  click(beside(name));
  if (around && around !== document.body && around.isConnected) {
    click(around);
  }
}

const sharedCases: readonly ContractCase[] = OVERLAYS.flatMap(({ member, draw }): ContractCase[] => [
  {
    name: `${member}: is a dialog with its title as the name, and nothing while it is closed`,
    run: async (ui) => {
      const page = show(ui, draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, <p>Content</p>));
      expect(isShown(screen.queryByText('Content'))).toBe(false);
      page.rerender(draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, <p>Content</p>));
      expect(dialog('Create').getAttribute('aria-modal')).toBe('true');
      page.rerender(draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, <p>Content</p>));
      await goes(() => screen.queryByText('Content'));
    },
  },
  {
    name: `${member}: two at once have a name each`,
    run: (ui) => {
      show(ui, <>
        {draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, 'One')}
        {draw(ui, { open: true, title: 'Is it you?', onClose: vi.fn() }, 'Two')}
      </>);
      const named = [...document.querySelectorAll('[role="dialog"]')].map((one) => referred(one, 'aria-labelledby')?.textContent);
      expect(named).toEqual(['Create', 'Is it you?']);
    },
  },
  {
    name: `${member}: takes the focus, keeps it and gives it back`,
    run: async (ui) => {
      const page = show(ui, <><button type="button">Open</button>{draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, <input aria-label="Name" />)}</>);
      const opener = screen.getByRole('button', { name: 'Open' });
      act(() => opener.focus());
      page.rerender(<><button type="button">Open</button>{draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, <input aria-label="Name" />)}</>);
      await settle();
      expect(dialog('Create').parentElement?.contains(document.activeElement)).toBe(true);
      // As the Tab key does behind the last button.
      act(() => opener.focus());
      await settle(60);
      expect(document.activeElement).not.toBe(opener);
      page.rerender(<><button type="button">Open</button>{draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, <input aria-label="Name" />)}</>);
      await settle(ANIMATION);
      expect(document.activeElement).toBe(opener);
    },
  },
  {
    // A button that is switched off while the server answers loses it, and so does one that another dialog has replaced.
    name: `${member}: has the focus itself when what had it in there is gone`,
    run: async (ui) => {
      const page = show(ui, draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, <input aria-label="Name" />));
      await settle();
      act(() => screen.getByLabelText('Name').focus());
      page.rerender(draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, 'Done'));
      await settle(100);
      expect(dialog('Create').contains(document.activeElement)).toBe(true);
    },
  },
  {
    name: `${member}: leaves the focus where its content has put it`,
    run: async (ui) => {
      show(ui, draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, <input autoFocus aria-label="Name" />));
      await settle();
      expect(document.activeElement?.getAttribute('aria-label')).toBe('Name');
    },
  },
  {
    name: `${member}: Escape closes only the one on top`,
    run: async (ui) => {
      const below = vi.fn();
      const onTop = vi.fn();
      show(ui, <>
        {draw(ui, { open: true, title: 'Create', onClose: below }, 'One')}
        {draw(ui, { open: true, title: 'Is it you?', onClose: onTop }, 'Two')}
      </>);
      await settle();
      press('Escape');
      expect([below.mock.calls.length, onTop.mock.calls.length]).toEqual([0, 1]);
    },
  },
  {
    name: `${member}: does not close by Escape or beside it when the page forbids it`,
    run: async (ui) => {
      const close = vi.fn();
      show(ui, draw(ui, { open: true, title: 'Create', onClose: close, escape: false, mask: false }, 'Content'));
      await settle();
      press('Escape');
      pressBeside('Create');
      expect(close).not.toHaveBeenCalled();
    },
  },
  {
    // The second press of a double click would do once more what the first one has done.
    name: `${member}: takes no press any more while it closes`,
    run: async (ui) => {
      const page = show(ui, draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, 'Content'));
      await settle(ANIMATION);
      expect(takesPress(screen.queryByText('Content'))).toBe(true);
      page.rerender(draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, 'Content'));
      expect(takesPress(screen.queryByText('Content'))).toBe(false);
    },
  },
  {
    name: `${member}: closes by a press beside it, not by a drag that only ends there`,
    run: async (ui) => {
      const close = vi.fn();
      show(ui, draw(ui, { open: true, title: 'Create', onClose: close }, <input aria-label="Name" />));
      await settle();
      const input = screen.getByRole('textbox');
      dragOut(input, beside('Create'));
      dragOut(input, dialog('Create').parentElement ?? document.body);
      expect(close).not.toHaveBeenCalled();
      pressBeside('Create');
      expect(close).toHaveBeenCalled();
    },
  },
  {
    name: `${member}: its close button has a name and sends no form around it`,
    run: async (ui) => {
      const close = vi.fn();
      const submit = vi.fn((event: { preventDefault(): void }) => event.preventDefault());
      show(ui, <form onSubmit={submit}>{draw(ui, { open: true, title: 'Create', onClose: close }, 'Content')}</form>);
      await settle();
      fireEvent.click(screen.getByRole('button', { name: /close/i }));
      expect([close.mock.calls.length, submit.mock.calls.length]).toEqual([1, 0]);
    },
  },
  {
    name: `${member}: the page below does not scroll meanwhile`,
    run: async (ui) => {
      const page = show(ui, draw(ui, { open: true, title: 'Create', onClose: vi.fn() }, 'Content'));
      await settle();
      expect(document.body.style.overflow).toBe('hidden');
      page.rerender(draw(ui, { open: false, title: 'Create', onClose: vi.fn() }, 'Content'));
      await settle(ANIMATION);
      expect(document.body.style.overflow).not.toBe('hidden');
    },
  },
]);

const modalCases: readonly ContractCase[] = [
  {
    name: 'Modal: its test id is on the dialog itself',
    run: (ui) => {
      show(ui, <ui.Modal open title="Delete" onClose={vi.fn()} data-testid="it" />);
      expect(screen.getByTestId('it')).toBe(screen.getByRole('dialog', { name: 'Delete' }));
    },
  },
  {
    name: 'Drawer: its test id is on the dialog itself',
    run: (ui) => {
      show(ui, <ui.Drawer open title="Filter" onClose={vi.fn()} data-testid="it" />);
      expect(screen.getByTestId('it')).toBe(screen.getByRole('dialog', { name: 'Filter' }));
    },
  },
  {
    name: 'Modal: its own buttons confirm and cancel',
    run: (ui) => {
      const [close, confirm, cancel] = [vi.fn(), vi.fn(), vi.fn()];
      show(ui, <ui.Modal open title="Delete" confirmText="Delete it" cancelText="Keep it" onClose={close} onConfirm={confirm} onCancel={cancel} />);
      fireEvent.click(screen.getByRole('button', { name: 'Delete it' }));
      fireEvent.click(screen.getByRole('button', { name: 'Keep it' }));
      expect([close.mock.calls.length, confirm.mock.calls.length, cancel.mock.calls.length]).toEqual([0, 1, 1]);
    },
  },
  {
    name: 'Modal: the button that cancels closes when the page says nothing else',
    run: (ui) => {
      const close = vi.fn();
      show(ui, <ui.Modal open title="Delete" onClose={close} onConfirm={vi.fn()} />);
      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      expect(close).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Modal: confirms once while it is loading, and keeps the name of the button',
    run: (ui) => {
      const confirm = vi.fn();
      show(ui, <ui.Modal open title="Delete" confirmText="Delete it" confirmLoading onClose={vi.fn()} onConfirm={confirm} />);
      const button = screen.getByRole<HTMLButtonElement>('button', { name: /Delete it/ });
      fireEvent.click(button);
      expect(button.disabled).toBe(true);
      expect(confirm).not.toHaveBeenCalled();
    },
  },
  {
    name: 'Modal: has only the parts the page asks for',
    run: (ui) => {
      const page = show(ui, <ui.Modal open title="Delete" showCancel={false} onClose={vi.fn()} onConfirm={vi.fn()} />);
      expect(screen.queryByRole('button', { name: 'Cancel' })).toBeNull();
      page.rerender(<ui.Modal open title="Delete" footer={null} showCloseButton={false} onClose={vi.fn()} onConfirm={vi.fn()} />);
      expect(screen.queryAllByRole('button')).toEqual([]);
      page.rerender(<ui.Modal open title="Delete" footer={<button type="button">Later</button>} onClose={vi.fn()} onConfirm={vi.fn()} />);
      expect(within(dialog('Delete')).queryByRole('button', { name: 'OK' })).toBeNull();
      expect(within(dialog('Delete')).getByRole('button', { name: 'Later' })).toBeTruthy();
    },
  },
  {
    name: 'Modal: tells once that it has opened and once that it has closed',
    run: async (ui) => {
      const [opened, closed] = [vi.fn(), vi.fn()];
      // The page gives new functions with each render, as a page does.
      const modal = (open: boolean) => <ui.Modal open={open} title="Create" onClose={vi.fn()} afterOpen={() => opened()} afterClose={() => closed()} />;
      const page = show(ui, modal(false));
      await settle(ANIMATION);
      expect([opened.mock.calls.length, closed.mock.calls.length]).toEqual([0, 0]);
      page.rerender(modal(true));
      await settle(ANIMATION);
      page.rerender(modal(true));
      await settle(ANIMATION);
      expect([opened.mock.calls.length, closed.mock.calls.length]).toEqual([1, 0]);
      page.rerender(modal(false));
      await settle(ANIMATION);
      expect([opened.mock.calls.length, closed.mock.calls.length]).toEqual([1, 1]);
    },
  },
  {
    name: 'Drawer: has its extra and its footer, and no close button when the page wants none',
    run: (ui) => {
      show(ui, <ui.Drawer open title="Filter" closable={false} extra={<button type="button">Help</button>} footer={<button type="button">Apply</button>} onClose={vi.fn()} />);
      expect(screen.getAllByRole('button').map((one) => one.textContent)).toEqual(['Help', 'Apply']);
    },
  },
  {
    name: 'Drawer: tells when it has opened and when it has closed',
    run: async (ui) => {
      const change = vi.fn();
      const drawer = (open: boolean) => <ui.Drawer open={open} title="Filter" onClose={vi.fn()} afterOpenChange={change}>Content</ui.Drawer>;
      const page = show(ui, drawer(false));
      page.rerender(drawer(true));
      await settle(ANIMATION);
      page.rerender(drawer(false));
      await settle(ANIMATION);
      expect(change.mock.calls).toEqual([[true], [false]]);
    },
  },
];

/** A page that opens a popover and hears of it. */
function PopoverPage({ ui, heard }: { ui: UIAdapter; heard(open: boolean): void }): JSX.Element {
  const [open, setOpen] = useState(false);
  return (
    <ui.Popover open={open} trigger="click" title="Status" content="All is well"
      onOpenChange={(next) => { heard(next); setOpen(next); }}>
      <button type="button">More</button>
    </ui.Popover>
  );
}

const smallCases: readonly ContractCase[] = [
  {
    name: 'Popconfirm: asks first, and confirms once',
    run: async (ui) => {
      const [confirm, cancel] = [vi.fn(), vi.fn()];
      show(ui, <ui.Popconfirm title="Delete it?" okText="Yes" cancelText="No" onConfirm={confirm} onCancel={cancel}><button type="button">Delete</button></ui.Popconfirm>);
      expect(screen.queryByText('Delete it?')).toBeNull();
      click(screen.getByRole('button', { name: 'Delete' }));
      await settle();
      fireEvent.click(screen.getByRole('button', { name: 'Yes' }));
      await settle(ANIMATION);
      expect([confirm.mock.calls.length, cancel.mock.calls.length]).toEqual([1, 0]);
      expect(isShown(screen.queryByText('Delete it?'))).toBe(false);
    },
  },
  {
    name: 'Popconfirm: Escape cancels it, and the focus is where it was',
    run: async (ui) => {
      const cancel = vi.fn();
      show(ui, <ui.Popconfirm title="Delete it?" onCancel={cancel}><button type="button">Delete</button></ui.Popconfirm>);
      const opener = screen.getByRole('button', { name: 'Delete' });
      act(() => opener.focus());
      click(opener);
      await settle();
      expect(document.activeElement).not.toBe(opener);
      press('Escape');
      await settle(ANIMATION);
      expect(cancel).toHaveBeenCalledTimes(1);
      expect(document.activeElement).toBe(opener);
    },
  },
  {
    name: 'Popconfirm: asks nothing while it is disabled',
    run: async (ui) => {
      show(ui, <ui.Popconfirm title="Delete it?" disabled><button type="button">Delete</button></ui.Popconfirm>);
      click(screen.getByRole('button', { name: 'Delete' }));
      await settle();
      expect(screen.queryByText('Delete it?')).toBeNull();
    },
  },
  {
    name: 'Popover and Popconfirm: take no press any more while they close',
    run: async (ui) => {
      const popover = (open: boolean) => <ui.Popover open={open} trigger="click" content="All is well"><button type="button">More</button></ui.Popover>;
      const page = show(ui, popover(true));
      await settle(ANIMATION);
      expect(takesPress(screen.queryByText('All is well'))).toBe(true);
      page.rerender(popover(false));
      expect(takesPress(screen.queryByText('All is well'))).toBe(false);
      await settle(ANIMATION);
      page.rerender(<ui.Popconfirm title="Delete it?" okText="Yes"><button type="button">Delete</button></ui.Popconfirm>);
      click(screen.getByRole('button', { name: 'Delete' }));
      await settle(ANIMATION);
      const yes = screen.getByRole('button', { name: 'Yes' });
      expect(takesPress(yes)).toBe(true);
      click(yes);
      await settle();
      expect(takesPress(yes.isConnected ? yes : null)).toBe(false);
    },
  },
  {
    name: 'Popover: opens by a click, tells the page, and closes by Escape',
    run: async (ui) => {
      const heard = vi.fn();
      show(ui, <PopoverPage ui={ui} heard={heard} />);
      click(screen.getByRole('button', { name: 'More' }));
      await settle(ANIMATION);
      expect(isShown(screen.queryByText('All is well'))).toBe(true);
      press('Escape');
      await settle(ANIMATION);
      expect(heard.mock.calls).toEqual([[true], [false]]);
      expect(isShown(screen.queryByText('All is well'))).toBe(false);
    },
  },
  {
    name: 'Popover: opens where the focus is, for somebody without a mouse',
    run: async (ui) => {
      show(ui, <ui.Popover trigger={['hover', 'focus']} content="All is well"><button type="button">More</button></ui.Popover>);
      tabTo(screen.getByRole('button', { name: 'More' }));
      await settle(ANIMATION);
      expect(isShown(screen.queryByText('All is well'))).toBe(true);
    },
  },
  {
    name: 'Popover: one for the mouse opens by a press, too, as a finger has nothing else, and closes by a press elsewhere',
    run: async (ui) => {
      show(ui, <><ui.Popover content="All is well"><button type="button">More</button></ui.Popover><p>Below</p></>);
      fireEvent.click(screen.getByRole('button', { name: 'More' }));
      await settle(ANIMATION);
      expect(isShown(screen.queryByText('All is well'))).toBe(true);
      click(screen.getByText('Below'));
      await goes(() => screen.queryByText('All is well'));
    },
  },
  {
    name: 'Tooltip: shows at the focus, describes its element and goes with the focus',
    run: async (ui) => {
      show(ui, <ui.Tooltip title="Save changes" enterDelay={0}><button type="button">Save</button></ui.Tooltip>);
      const button = screen.getByRole('button', { name: 'Save' });
      tabTo(button);
      await settle(ANIMATION);
      expect(screen.getByRole('tooltip').textContent).toBe('Save changes');
      expect(description(button)).toBe('Save changes');
      act(() => button.blur());
      await goes(() => screen.queryByRole('tooltip'));
    },
  },
  {
    name: 'Tooltip: says nothing while it is disabled',
    run: async (ui) => {
      show(ui, <ui.Tooltip title="Save changes" enterDelay={0} disabled><button type="button">Save</button></ui.Tooltip>);
      tabTo(screen.getByRole('button'));
      await settle(ANIMATION);
      expect(screen.queryByText('Save changes')).toBeNull();
    },
  },
  {
    name: 'message: is read out, an error at once',
    run: async (ui) => {
      act(() => {
        ui.message.success('Saved');
        ui.message.error('Not saved');
      });
      await settle();
      const role = (text: string) => screen.getByText(text).closest('[role]')?.getAttribute('role');
      expect(['status', 'alert']).toContain(role('Saved'));
      expect(role('Not saved')).toBe('alert');
    },
  },
  {
    name: 'message: goes by itself after its time, and the page hears it once',
    run: async (ui) => {
      const close = vi.fn();
      act(() => {
        ui.message.info({ content: 'Saved', duration: ANIMATION, onClose: close });
      });
      await settle();
      expect(screen.getByText('Saved')).toBeTruthy();
      await settle(2 * ANIMATION);
      expect(screen.queryByText('Saved')).toBeNull();
      expect(close).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'message: closes by its named button or by the page',
    run: async (ui) => {
      let destroy: () => void = () => undefined;
      act(() => {
        ui.message.warning({ content: 'Check it', closable: true, duration: 0 });
        destroy = ui.message.loading('Sending');
      });
      await settle();
      fireEvent.click(screen.getByRole('button', { name: /close/i }));
      await goes(() => screen.queryByText('Check it'));
      act(() => destroy());
      await goes(() => screen.queryByText('Sending'));
    },
  },
  {
    name: 'message: a second one of the same key takes the place of the first',
    run: async (ui) => {
      act(() => {
        ui.message.loading({ key: 'save', content: 'Sending' });
        ui.message.success({ key: 'save', content: 'Saved' });
      });
      await goes(() => screen.queryByText('Sending'));
      expect(screen.getByText('Saved')).toBeTruthy();
      act(() => ui.message.destroy('save'));
      await goes(() => screen.queryByText('Saved'));
    },
  },
];

export const overlayCases: readonly ContractCase[] = [...sharedCases, ...modalCases, ...smallCases];
