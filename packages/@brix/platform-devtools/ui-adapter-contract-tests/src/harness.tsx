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
 * @file What the cases share: a case, rendering as a host does, and a user's hands.
 */
import type { UIAdapter } from '@brix-sdk/runtime-sdk-api-web';
import { act, fireEvent, render, screen, within, type RenderResult } from '@testing-library/react';
import type { ReactElement, ReactNode } from 'react';
import { expect } from 'vitest';

export interface ContractCase {
  /** `<member>: <what a page or a user can rely on>`; an adapter's list of known gaps uses it. */
  readonly name: string;
  run(ui: UIAdapter): void | Promise<void>;
}

/** Renders inside the adapter's own ThemeProvider, as the host does; `rerender` takes the bare content again. */
export function show(ui: UIAdapter, content: ReactNode): RenderResult {
  const page = (inner: ReactNode): ReactElement => <ui.ThemeProvider>{inner}</ui.ThemeProvider>;
  const result = render(page(content));
  return { ...result, rerender: (inner) => result.rerender(page(inner)) };
}

/** Presses a key where the focus is, as a keyboard does. */
export function press(key: string): void {
  const target = document.activeElement ?? document.body;
  fireEvent.keyDown(target, { key, code: key });
  fireEvent.keyUp(target, { key, code: key });
}

/** A whole click: a component may listen to any part of it. */
export function click(element: Element): void {
  fireEvent.mouseDown(element);
  fireEvent.mouseUp(element);
  fireEvent.click(element);
}

/** Presses on one element and lets go over another; the browser then sends the click to what holds both. */
export function dragOut(from: Element, to: Element): void {
  let both: Element = to;
  while (!both.contains(from) && both.parentElement) {
    both = both.parentElement;
  }
  fireEvent.mouseDown(from);
  fireEvent.mouseUp(to);
  fireEvent.click(both);
}

/** Lets effects, timers of zero length and short animations come to their end. In short steps, as React draws what a timer changes only at the end of an `act`. */
export async function settle(milliseconds = 0): Promise<void> {
  const end = Date.now() + milliseconds;
  do {
    await act(async () => {
      await new Promise((resolve) => {
        setTimeout(resolve, Math.min(milliseconds, 40));
      });
    });
  } while (Date.now() < end);
}

/** Moves the focus as the Tab key does: an adapter may tell it from the focus that a mouse leaves. */
export function tabTo(element: HTMLElement): void {
  fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Tab' });
  act(() => element.focus());
  fireEvent.keyUp(element, { key: 'Tab' });
}

/** Picks an option of a Select by its label, whether the adapter draws the browser's own list or one of its own. */
export function choose(select: HTMLElement, label: string): void {
  if (select instanceof HTMLSelectElement) {
    const option = within(select).getByRole<HTMLOptionElement>('option', { name: label });
    if (select.multiple) {
      option.selected = !option.selected;
      fireEvent.change(select);
    } else {
      fireEvent.change(select, { target: { value: option.value } });
    }
    return;
  }
  fireEvent.mouseDown(select);
  click(screen.getByRole('option', { name: label }));
}

/** The one element an ARIA reference attribute of the given element names, or null when it names none or several. */
export function referred(element: Element, attribute: string): HTMLElement | null {
  const id = (element.getAttribute(attribute) ?? '').split(/\s+/)[0];
  const found = id ? document.querySelectorAll<HTMLElement>(`[id="${id}"]`) : [];
  return found.length === 1 ? found[0] ?? null : null;
}

/** The text that describes an element to a screen reader. */
export function description(element: Element): string {
  return (element.getAttribute('aria-describedby') ?? '')
    .split(/\s+/)
    .map((id) => (id ? document.getElementById(id)?.textContent ?? '' : ''))
    .join(' ')
    .trim();
}

/** Whether a user sees and reaches the element: neither it nor anything around it is hidden or shrunk to nothing. */
export function isShown(element: Element | null): boolean {
  for (let current = element; current; current = current.parentElement) {
    const style = window.getComputedStyle(current);
    if (style.display === 'none' || style.visibility === 'hidden' || style.transform.startsWith('scale(0)')
      || current.getAttribute('aria-hidden') === 'true') {
      return false;
    }
  }
  return element !== null && element.isConnected;
}

/** Whether a mouse or a finger still reaches the element: it does not when it is gone or lets every press through. */
export function takesPress(element: Element | null): boolean {
  return element !== null && window.getComputedStyle(element).pointerEvents !== 'none';
}

/** Waits until the element is gone or hidden: its animation ends later on a busy machine. */
export async function goes(find: () => Element | null): Promise<void> {
  const end = Date.now() + 3000;
  while (isShown(find()) && Date.now() < end) {
    await settle(40);
  }
  expect(isShown(find())).toBe(false);
}

/** Whether a screen reader hears that only some are chosen: the browser's own state of the box, or the one of ARIA. */
export function isPartlyChecked(box: HTMLElement): boolean {
  return (box as HTMLInputElement).indeterminate === true || box.getAttribute('aria-checked') === 'mixed';
}
