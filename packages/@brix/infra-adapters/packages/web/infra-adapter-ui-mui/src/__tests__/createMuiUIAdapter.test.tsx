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
import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { createMuiUIAdapter } from '../adapter';

const ui = createMuiUIAdapter({ tokens: { primary: '#123456' }, styleNonce: 'of-this-page' });

describe('createMuiUIAdapter', () => {
  afterEach(() => {
    act(() => ui.message.destroyAll());
    cleanup();
  });

  it('writes each style with the nonce of the page, also those of a message', () => {
    render(<ui.ThemeProvider><ui.Button>Save</ui.Button><ui.Spin /></ui.ThemeProvider>);
    const before = document.querySelectorAll('style').length;
    act(() => { ui.message.success('Saved'); });
    const styles = [...document.querySelectorAll('style')];
    expect(styles.length).toBeGreaterThan(before);
    expect(styles.filter((style) => style.nonce !== 'of-this-page')).toEqual([]);
  });

  it('tells the tokens that the host gives before anything is drawn', () => {
    expect(createMuiUIAdapter({ tokens: { primary: '#123456' } }).getThemeTokens().primary).toBe('#123456');
  });

  it('draws with the tokens that the host gives', () => {
    render(<ui.ThemeProvider><ui.Button>Save</ui.Button></ui.ThemeProvider>);
    expect(ui.getThemeTokens().primary).toBe('#123456');
    expect(getComputedStyle(screen.getByRole('button', { name: 'Save' })).getPropertyValue('--variant-containedBg')).toBe('#123456');
  });
});
