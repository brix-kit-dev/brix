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
 * @file The tests that every implementation of BrixUI's {@link UIAdapter} has to pass.
 *
 * An adapter's own test calls {@link testUIAdapter} once. What a case asks for is promised by the contract (the props of
 * `@brix-sdk/runtime-sdk-api-web`) or by the WAI-ARIA Authoring Practices, never by the library behind the adapter: a
 * case finds its elements by role, name and test id, as a page's test and a screen reader do.
 */
import type { UIAdapter } from '@brix-sdk/runtime-sdk-api-web';
import { cleanup } from '@testing-library/react';
import { act } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ContractCase } from './harness';
import { componentCases } from './components';
import { displayCases } from './cases/display';
import { inputCases } from './cases/inputs';
import { navigationCases } from './cases/navigation';
import { overlayCases } from './cases/overlays';

/** React's warnings about what an adapter draws. The others are about what a case gives it, such as a value without a handler. */
const WRONG_MARKUP = /does not recognize the|non-boolean attribute|Unknown event handler|Invalid DOM property|validateDOMNesting|unique "key"|cannot be given refs/;

export interface UIAdapterUnderTest {
  readonly adapter: UIAdapter;
  /**
   * The cases the adapter does not pass yet, by name. Each is run all the same and has to fail: one that passes turns
   * the run red until it is taken off, so the list only gets shorter. An adapter for production has none.
   */
  readonly knownGaps?: readonly string[];
}

export function testUIAdapter(name: string, { adapter, knownGaps = [] }: UIAdapterUnderTest): void {
  const warnings: string[] = [];
  const cases: ContractCase[] = [
    ...componentCases(),
    ...inputCases,
    ...overlayCases,
    ...displayCases,
    ...navigationCases,
    // The last one, as it is about what all the others have drawn: React gives each of its warnings only once.
    { name: 'React has nothing against the markup of any component', run: () => expect(warnings).toEqual([]) },
  ];
  const gaps = new Set(knownGaps);

  describe(`${name} keeps the contract of UIAdapter`, () => {
    beforeEach(() => {
      vi.useRealTimers();
      const { error } = console;
      vi.spyOn(console, 'error').mockImplementation((...args: unknown[]) => {
        if (WRONG_MARKUP.test(String(args[0]))) {
          warnings.push(args.map(String).join(' ').slice(0, 600));
        } else {
          error(...args);
        }
      });
    });

    // Also what a failed case has left behind: its mocks, messages and elements.
    afterEach(() => {
      vi.useRealTimers();
      vi.restoreAllMocks();
      vi.unstubAllGlobals();
      act(() => adapter.message.destroyAll());
      cleanup();
    });

    it('names each case once, and each known gap is a case', () => {
      const names = cases.map((one) => one.name);
      expect(names.filter((one, index) => names.indexOf(one) !== index)).toEqual([]);
      expect([...gaps].filter((gap) => !names.includes(gap))).toEqual([]);
      expect(knownGaps.length).toBe(gaps.size);
    });

    for (const one of cases) {
      (gaps.has(one.name) ? it.fails : it)(one.name, () => one.run(adapter));
    }
  });
}
