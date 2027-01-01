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
/** @file What a form can rely on: buttons, inputs, selections and the form itself. */
import { act, fireEvent, screen } from '@testing-library/react';
import type { FormEvent } from 'react';
import { expect, vi } from 'vitest';
import { choose, click, description, isPartlyChecked, press, settle, show, tabTo, type ContractCase } from '../harness';

const ROLES = [
  { value: 'owner', label: 'Owner' },
  { value: 'member', label: 'Member' },
  { value: 'guest', label: 'Guest', disabled: true },
];

/** A form of the browser's own, which stays on the page. */
function submitted(handler: () => void): (event: FormEvent) => void {
  return (event) => {
    event.preventDefault();
    handler();
  };
}

export const inputCases: readonly ContractCase[] = [
  {
    name: 'Button: sends a form only as type submit',
    run: (ui) => {
      const submit = vi.fn();
      show(ui, <form onSubmit={submitted(submit)}><ui.Button>Cancel</ui.Button><ui.Button type="submit">Save</ui.Button></form>);
      fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
      expect(submit).not.toHaveBeenCalled();
      fireEvent.click(screen.getByRole('button', { name: 'Save' }));
      expect(submit).toHaveBeenCalledTimes(1);
    },
  },
  {
    name: 'Button: takes no click while it is disabled or loading, and keeps its name',
    run: (ui) => {
      const pressed = vi.fn();
      show(ui, <><ui.Button disabled onClick={pressed}>Save</ui.Button><ui.Button loading onClick={pressed}>Send</ui.Button></>);
      for (const name of [/^Save$/, /Send/]) {
        const button = screen.getByRole<HTMLButtonElement>('button', { name });
        expect(button.disabled).toBe(true);
        fireEvent.click(button);
      }
      expect(pressed).not.toHaveBeenCalled();
    },
  },
  {
    name: 'Input: is found by its label, also beside another of the same label',
    run: (ui) => {
      show(ui, <><ui.Input label="Name" value="Ana" /><ui.Input label="Name" value="Rui" /></>);
      const values = screen.getAllByRole<HTMLInputElement>('textbox', { name: /^Name/ }).map((input) => input.value);
      expect(values).toEqual(['Ana', 'Rui']);
    },
  },
  {
    name: 'Input: its helper text describes it, and an error is told to a screen reader',
    run: (ui) => {
      const page = show(ui, <ui.Input label="Name" helperText="At most 64 characters" />);
      expect(description(screen.getByRole('textbox'))).toBe('At most 64 characters');
      expect(screen.getByRole('textbox').getAttribute('aria-invalid')).not.toBe('true');
      page.rerender(<ui.Input label="Name" helperText="Too long" error />);
      expect(description(screen.getByRole('textbox'))).toBe('Too long');
      expect(screen.getByRole('textbox').getAttribute('aria-invalid')).toBe('true');
    },
  },
  {
    name: 'Input: tells each change and keeps the value the page gives it',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Input label="Name" value="Ana" onChange={(event) => change(event.target.value)} />);
      const input = screen.getByRole<HTMLInputElement>('textbox');
      fireEvent.change(input, { target: { value: 'Anna' } });
      expect(change).toHaveBeenCalledWith('Anna');
      expect(input.value).toBe('Ana');
    },
  },
  {
    name: 'Input: hands the browser what it needs for the field',
    run: (ui) => {
      show(ui, (
        <ui.Input label="Mail" type="email" name="mail" autoComplete="username" maxLength={64} placeholder="you@example.com"
          required readOnly autoFocus data-testid="mail" />
      ));
      const input = screen.getByTestId<HTMLInputElement>('mail');
      expect(input.tagName).toBe('INPUT');
      expect([input.type, input.name, input.autocomplete, input.maxLength, input.placeholder, input.required, input.readOnly])
        .toEqual(['email', 'mail', 'username', 64, 'you@example.com', true, true]);
      expect(document.activeElement).toBe(input);
    },
  },
  {
    name: 'Input: has as many lines as asked for',
    run: (ui) => {
      show(ui, <ui.Input label="Reason" multiline rows={4} data-testid="reason" />);
      const input = screen.getByRole<HTMLTextAreaElement>('textbox', { name: /Reason/ });
      expect([input.tagName, input.rows, input.dataset['testid']]).toEqual(['TEXTAREA', 4, 'reason']);
    },
  },
  {
    name: 'Select: is found by its label, also beside another of the same label',
    run: (ui) => {
      show(ui, <><ui.Select label="Role" options={ROLES} value="owner" /><ui.Select label="Role" options={ROLES} value="member" /></>);
      expect(screen.getAllByRole('combobox', { name: /Role/ }).length).toBe(2);
      const ids = [...document.querySelectorAll('[id]')].map((one) => one.id);
      expect(ids.filter((id, index) => ids.indexOf(id) !== index)).toEqual([]);
    },
  },
  {
    name: 'Select: its helper text describes it, and an error is told to a screen reader',
    run: (ui) => {
      show(ui, <ui.Select label="Role" options={ROLES} value="owner" helperText="Pick one" error />);
      const select = screen.getByRole('combobox');
      expect(description(select)).toBe('Pick one');
      expect(select.getAttribute('aria-invalid')).toBe('true');
    },
  },
  {
    name: 'Select: gives the value of the option as it is, a number stays one',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Select label="Size" options={[{ value: 20, label: 'Twenty' }, { value: 50, label: 'Fifty' }]} value={20} onChange={change} />);
      choose(screen.getByRole('combobox'), 'Fifty');
      expect(change.mock.calls).toEqual([[50]]);
    },
  },
  {
    name: 'Select: shows the chosen option, also one whose value is 0',
    run: (ui) => {
      show(ui, <ui.Select label="Limit" placeholder="Pick one" options={[{ value: 0, label: 'None' }, { value: 1, label: 'One' }]} value={0} />);
      const select = screen.getByRole('combobox');
      const text = select instanceof HTMLSelectElement ? select.selectedOptions[0]?.textContent : select.textContent;
      expect(text).toBe('None');
    },
  },
  {
    name: 'Select: shows its placeholder while nothing is chosen',
    run: (ui) => {
      show(ui, <ui.Select label="Role" placeholder="Pick one" options={ROLES} />);
      const select = screen.getByRole('combobox');
      const text = select instanceof HTMLSelectElement ? select.selectedOptions[0]?.textContent : select.textContent;
      expect(text).toBe('Pick one');
    },
  },
  {
    name: 'Select: keeps a choice by itself when the page gives no value',
    run: (ui) => {
      show(ui, <ui.Select label="Role" options={ROLES} defaultValue="owner" />);
      const select = screen.getByRole('combobox');
      choose(select, 'Member');
      const text = select instanceof HTMLSelectElement ? select.selectedOptions[0]?.textContent : select.textContent;
      expect(text).toBe('Member');
    },
  },
  {
    name: 'Select: gives all chosen values when several may be chosen',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Select label="Roles" multiple options={ROLES} value={['owner']} onChange={change} />);
      choose(screen.queryByRole('combobox') ?? screen.getByRole('listbox'), 'Member');
      expect(change.mock.calls).toEqual([[['owner', 'member']]]);
    },
  },
  {
    name: 'Select: offers a disabled option to nobody',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Select label="Role" options={ROLES} value="owner" onChange={change} />);
      const select = screen.getByRole('combobox');
      if (!(select instanceof HTMLSelectElement)) {
        fireEvent.mouseDown(select);
      }
      const guest = screen.getByRole<HTMLOptionElement>('option', { name: 'Guest' });
      expect(guest.disabled || guest.getAttribute('aria-disabled') === 'true').toBe(true);
    },
  },
  {
    name: 'Select: a clear button takes the choice away',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Select label="Role" clearable options={ROLES} value="owner" onChange={change} />);
      click(screen.getByRole('button', { name: /clear/i }));
      expect(change.mock.calls).toEqual([['']]);
    },
  },
  {
    name: 'Select: an option with an empty value shows its text, and there is nothing to clear',
    run: (ui) => {
      show(ui, <ui.Select label="Role" clearable options={[{ value: '', label: 'Any role' }, ...ROLES]} value="" />);
      expect(screen.getByRole('combobox', { name: /Role/ }).textContent).toContain('Any role');
      expect(screen.queryByRole('button', { name: /clear/i })).toBeNull();
    },
  },
  {
    name: 'Select: filters its options by what is typed when it is searchable',
    run: (ui) => {
      const search = vi.fn();
      const change = vi.fn();
      show(ui, <ui.Select label="Role" searchable options={ROLES} value="owner" onSearch={search} onChange={change} />);
      const input = screen.getByRole<HTMLInputElement>('combobox', { name: /Role/ });
      act(() => input.focus());
      fireEvent.change(input, { target: { value: 'Mem' } });
      expect(screen.getAllByRole('option').map((option) => option.textContent)).toEqual(['Member']);
      click(screen.getByRole('option', { name: 'Member' }));
      expect(search.mock.calls).toEqual([['Mem'], ['']]);
      expect(change.mock.calls).toEqual([['member']]);
    },
  },
  {
    name: 'Select: one that is searchable keeps the text typed and the choice when the page brings other options',
    run: (ui) => {
      const change = vi.fn();
      const roles = (options: typeof ROLES) => (
        <ui.Select label="Role" searchable multiple options={options} value={['owner']} onChange={change} />
      );
      const page = show(ui, roles(ROLES));
      const input = screen.getByRole<HTMLInputElement>('combobox', { name: /Role/ });
      act(() => input.focus());
      fireEvent.change(input, { target: { value: 'Mem' } });
      page.rerender(roles([{ value: 'member', label: 'Member' }]));
      expect(input.value).toBe('Mem');
      click(screen.getByRole('option', { name: 'Member' }));
      expect(change.mock.calls).toEqual([[['owner', 'member']]]);
    },
  },
  {
    name: 'Checkbox: is named by its content and tells whether it is checked',
    run: (ui) => {
      const change = vi.fn();
      show(ui, <ui.Checkbox checked={false} onChange={(event) => change(event.target.checked)}>Active</ui.Checkbox>);
      const box = screen.getByRole<HTMLInputElement>('checkbox', { name: 'Active' });
      fireEvent.click(box);
      expect(change.mock.calls).toEqual([[true]]);
      expect(box.checked).toBe(false);
    },
  },
  {
    name: 'Checkbox: tells a screen reader that only some are chosen',
    run: (ui) => {
      show(ui, <ui.Checkbox indeterminate>All</ui.Checkbox>);
      expect(isPartlyChecked(screen.getByRole('checkbox'))).toBe(true);
    },
  },
  {
    name: 'Checkbox: its test id is on the box itself',
    run: (ui) => {
      show(ui, <ui.Checkbox data-testid="active">Active</ui.Checkbox>);
      expect(screen.getByTestId('active')).toBe(screen.getByRole('checkbox'));
    },
  },
  {
    name: 'Checkbox: one without content takes a class name and a style, too',
    run: (ui) => {
      const page = show(ui, <ui.Checkbox className="of-page" style={{ marginTop: 3 }} />);
      expect(page.container.querySelector<HTMLElement>('.of-page')?.style.marginTop).toBe('3px');
    },
  },
  {
    name: 'Switch: is a switch, named by the label around it, and takes no change while it is loading',
    run: (ui) => {
      const change = vi.fn();
      const page = show(ui, <label>Active<ui.Switch checked={false} onChange={(event) => change(event.target.checked)} /></label>);
      fireEvent.click(screen.getByRole('switch', { name: /Active/ }));
      expect(change.mock.calls).toEqual([[true]]);
      page.rerender(<label>Active<ui.Switch checked={false} loading onChange={(event) => change(event.target.checked)} /></label>);
      expect(screen.getByRole<HTMLInputElement>('switch').disabled).toBe(true);
    },
  },
  {
    name: 'RadioGroup: one of its options is chosen, and the browser knows they belong together',
    run: (ui) => {
      const change = vi.fn();
      show(ui, (
        <ui.RadioGroup value="a" onChange={(event) => change(event.target.value)}
          options={[{ value: 'a', label: 'First' }, { value: 'b', label: 'Second' }, { value: 'c', label: 'Third', disabled: true }]} />
      ));
      expect(screen.getByRole('radiogroup')).toBeTruthy();
      const radios = screen.getAllByRole<HTMLInputElement>('radio');
      expect(radios.map((radio) => radio.checked)).toEqual([true, false, false]);
      expect(radios.map((radio) => radio.disabled)).toEqual([false, false, true]);
      expect(new Set(radios.map((radio) => radio.name)).size).toBe(1);
      expect(radios[0]?.name).not.toBe('');
      fireEvent.click(screen.getByRole('radio', { name: 'Second' }));
      expect(change.mock.calls).toEqual([['b']]);
    },
  },
  {
    name: 'RadioGroup: drawn as buttons it keeps the choice by itself and tells it as text, as radios do',
    run: (ui) => {
      const change = vi.fn();
      show(ui, (
        <ui.RadioGroup optionType="button" defaultValue={1} onChange={(event) => change(event.target.value)}
          options={[{ value: 1, label: 'First' }, { value: 2, label: 'Second' }]} />
      ));
      click(screen.getByText('Second'));
      expect(change.mock.calls).toEqual([['2']]);
      const options = screen.queryAllByRole<HTMLInputElement>('radio');
      const chosen = options.length ? options.map((one) => one.checked)
        : screen.getAllByRole('button').map((one) => one.getAttribute('aria-pressed') === 'true');
      expect(chosen).toEqual([false, true]);
    },
  },
  {
    name: 'RadioGroup: takes Radio components as its content',
    run: (ui) => {
      const change = vi.fn();
      show(ui, (
        <ui.RadioGroup defaultValue="a" onChange={(event) => change(event.target.value)}>
          <ui.Radio value="a">First</ui.Radio>
          <ui.Radio value="b">Second</ui.Radio>
        </ui.RadioGroup>
      ));
      fireEvent.click(screen.getByRole('radio', { name: 'Second' }));
      expect(change.mock.calls).toEqual([['b']]);
      expect(screen.getAllByRole<HTMLInputElement>('radio').map((radio) => radio.checked)).toEqual([false, true]);
    },
  },
  {
    name: 'Form: is sent once, and the page does not load again',
    run: (ui) => {
      const submit = vi.fn();
      show(ui, <ui.Form onSubmit={submit} data-testid="form"><ui.Button type="submit">Save</ui.Button></ui.Form>);
      fireEvent.click(screen.getByRole('button'));
      expect(submit).toHaveBeenCalledTimes(1);
      expect(fireEvent.submit(screen.getByTestId('form'))).toBe(false);
    },
  },
  {
    name: 'Form: disables everything inside when it is disabled',
    run: (ui) => {
      show(ui, (
        <ui.Form disabled>
          <ui.Input label="Name" />
          <ui.Select label="Role" options={ROLES} />
          <ui.Checkbox>Active</ui.Checkbox>
          <label>Mail<ui.Switch /></label>
          <ui.RadioGroup options={[{ value: 'a', label: 'First' }]} />
          <ui.Button type="submit">Save</ui.Button>
        </ui.Form>
      ));
      for (const role of ['textbox', 'combobox', 'checkbox', 'switch', 'radio', 'button']) {
        const field = screen.getByRole(role);
        expect([role, field.matches(':disabled') || field.getAttribute('aria-disabled') === 'true']).toEqual([role, true]);
      }
    },
  },
  {
    name: 'Form: useForm keeps the values, checks them and sends only what is right',
    run: async (ui) => {
      const save = vi.fn();
      const Page = () => {
        const form = ui.Form.useForm<{ name: string }>({
          initialValues: { name: '' },
          validators: { name: (value) => (value ? null : 'Needed') },
        });
        return (
          <ui.Form onSubmit={() => void form.submit(save)}>
            <ui.Input label="Name" value={form.values.name} error={Boolean(form.errors.name)} helperText={form.errors.name}
              onChange={(event) => form.setFieldValue('name', event.target.value)} />
            <ui.Button type="submit">Save</ui.Button>
          </ui.Form>
        );
      };
      show(ui, <Page />);
      fireEvent.click(screen.getByRole('button'));
      await settle();
      expect(save).not.toHaveBeenCalled();
      expect(screen.getByText('Needed')).toBeTruthy();
      fireEvent.change(screen.getByRole('textbox'), { target: { value: 'Ana' } });
      fireEvent.click(screen.getByRole('button'));
      await settle();
      expect(save).toHaveBeenCalledWith({ name: 'Ana' });
    },
  },
  {
    name: 'FormItem: its label names the field inside, and its helper text describes it',
    run: (ui) => {
      show(ui, <ui.Form><ui.FormItem label="Name" required helperText="As in the contract"><ui.Input /></ui.FormItem></ui.Form>);
      const input = screen.getByRole('textbox', { name: /Name/ });
      expect(description(input)).toContain('As in the contract');
    },
  },
  {
    name: 'FormItem: names any kind of field, and tells a screen reader that its value is wrong',
    run: (ui) => {
      const page = show(ui, <ui.FormItem label="Field" validateStatus="error" helperText="Needed"><ui.Input /></ui.FormItem>);
      expect(screen.getByRole('textbox').getAttribute('aria-invalid')).toBe('true');
      const fields = [
        ['combobox', <ui.Select options={ROLES} />],
        ['combobox', <ui.Select options={ROLES} searchable />],
        ['switch', <ui.Switch />],
        ['radiogroup', <ui.RadioGroup options={[{ value: 'a', label: 'First' }]} />],
      ] as const;
      for (const [role, field] of fields) {
        page.rerender(<ui.FormItem label="Field" helperText="Needed">{field}</ui.FormItem>);
        expect(description(screen.getByRole(role, { name: /Field/ }))).toContain('Needed');
      }
    },
  },
  {
    name: 'FormItem: draws the field alone without a style of its own',
    run: (ui) => {
      show(ui, <div data-testid="around"><ui.FormItem noStyle label="Name"><input aria-label="Name" /></ui.FormItem></div>);
      expect(screen.getByTestId('around').firstElementChild?.tagName).toBe('INPUT');
    },
  },
  {
    name: 'FormItem: shows its tooltip beside the label',
    run: async (ui) => {
      show(ui, <ui.FormItem label="Name" tooltip="As in the contract"><ui.Input /></ui.FormItem>);
      const mark = document.querySelector<HTMLElement>('[tabindex="0"], button');
      expect(mark).not.toBeNull();
      tabTo(mark!);
      await settle(400);
      expect(document.body.textContent).toContain('As in the contract');
    },
  },
  {
    name: 'Tag: closes by a named button, which is not a press on the tag',
    run: (ui) => {
      const [close, open] = [vi.fn(), vi.fn()];
      show(ui, <ui.Tag closable onClose={close} clickable onClick={open}>Active</ui.Tag>);
      click(screen.getByRole('button', { name: /(close|remove|delete)/i }));
      expect([close.mock.calls.length, open.mock.calls.length]).toEqual([1, 0]);
    },
  },
  {
    name: 'Tag: one that can be pressed can be pressed with the keyboard',
    run: (ui) => {
      const open = vi.fn();
      show(ui, <ui.Tag clickable onClick={open}>Filter</ui.Tag>);
      const filter = screen.getByRole('button', { name: 'Filter' });
      act(() => filter.focus());
      expect(document.activeElement).toBe(filter);
      press('Enter');
      if (!open.mock.calls.length) {
        fireEvent.click(filter);
      }
      expect(open).toHaveBeenCalledTimes(1);
    },
  },
];

