/* @vitest-environment jsdom */

import { act, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NativeModal } from './NativeModal';

vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);

const roots: Root[] = [];

/** Something of the page's that is rendered by itself, as the host's own dialog is beside the page's. */
function show(content: ReactNode): Root {
  const root = createRoot(document.body.appendChild(document.createElement('div')));
  roots.push(root);
  act(() => root.render(content));
  return root;
}

function dialog(testId: string): HTMLElement {
  return document.querySelector(`[data-testid="${testId}"]`) as HTMLElement;
}

function press(key: string): void {
  act(() => {
    (document.activeElement ?? document.body).dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true }));
  });
}

describe('NativeModal, one on top of another', () => {
  const closeForm = vi.fn();
  let form: Root;
  let submit: HTMLButtonElement;

  function theForm(close: () => void, isSending: boolean): ReactNode {
    return (
      <NativeModal open title="Create a tenant" onClose={close} data-testid="form">
        <input aria-label="Name" />
        <button type="button" disabled={isSending}>Create</button>
      </NativeModal>
    );
  }

  beforeEach(() => {
    closeForm.mockClear();
    form = show(theForm(closeForm, false));
    submit = dialog('form').querySelector('input ~ button') as HTMLButtonElement;
  });

  afterEach(() => {
    act(() => roots.splice(0).forEach((root) => root.unmount()));
    document.body.replaceChildren();
  });

  it('closes only the one on top when Escape is pressed', () => {
    const question = show(null);
    // It is gone before anybody else hears of the key.
    const cancel = vi.fn(() => flushSync(() => question.render(null)));
    act(() => question.render(<NativeModal open title="Is it you?" onClose={cancel} data-testid="question" />));
    // The one below is rendered again meanwhile, so that it listens after the one on top.
    act(() => form.render(theForm(() => closeForm(), true)));

    press('Escape');
    expect(cancel).toHaveBeenCalledTimes(1);
    expect(closeForm).not.toHaveBeenCalled();
    expect(document.body.style.overflow, 'the page below still does not scroll').toBe('hidden');

    press('Escape');
    expect(closeForm).toHaveBeenCalledTimes(1);
  });

  it('closes none when the one on top does not take Escape', () => {
    show(<NativeModal open title="Is it you?" closeOnEscape={false} onClose={vi.fn()} />);

    press('Escape');

    expect(closeForm).not.toHaveBeenCalled();
  });

  it('gives each its own name', () => {
    show(<NativeModal open title="Is it you?" onClose={vi.fn()} data-testid="question" />);

    const names = ['form', 'question'].map((testId) => {
      const id = dialog(testId).getAttribute('aria-labelledby') ?? '';
      return document.querySelectorAll(`[id="${id}"]`).length === 1 && document.getElementById(id)?.textContent;
    });

    expect(names).toEqual(['Create a tenant', 'Is it you?']);
  });

  it('has the focus in the one on top, and below again when that one has closed', () => {
    expect(dialog('form').contains(document.activeElement)).toBe(true);
    submit.focus();
    const question = show(<NativeModal open title="Is it you?" onClose={vi.fn()} data-testid="question" />);
    expect(dialog('question').contains(document.activeElement)).toBe(true);

    // As the Tab key does behind the last button.
    act(() => submit.focus());
    expect(dialog('question').contains(document.activeElement)).toBe(true);

    act(() => question.render(null));
    expect(document.activeElement).toBe(submit);
  });

  it('has the focus below although what had it takes none any more', () => {
    submit.focus();
    const question = show(<NativeModal open title="Is it you?" onClose={vi.fn()} />);
    act(() => form.render(theForm(closeForm, true)));

    act(() => question.render(null));

    expect(document.activeElement).toBe(dialog('form'));
  });
});

describe('NativeModal by itself', () => {
  afterEach(() => {
    act(() => roots.splice(0).forEach((root) => root.unmount()));
    document.body.replaceChildren();
  });

  it('leaves the focus where the content has put it, and gives it back to the page', () => {
    const opener = document.body.appendChild(document.createElement('button'));
    opener.focus();
    const page = show(null);
    act(() => page.render(
      <NativeModal open title="Create a tenant" onClose={vi.fn()}><input autoFocus aria-label="Name" /></NativeModal>,
    ));
    expect(document.activeElement?.getAttribute('aria-label')).toBe('Name');
    expect(document.body.style.overflow).toBe('hidden');

    act(() => page.render(null));

    expect(document.activeElement).toBe(opener);
    expect(document.body.style.overflow).toBe('');
  });
});
