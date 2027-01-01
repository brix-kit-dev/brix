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
import { Children, isValidElement, useRef, type ReactNode } from 'react';

/** The entries that a page writes as components inside. React keeps their keys apart from their props. */
export function entriesOf<P extends object>(children: ReactNode): Array<Omit<P, 'key'> & { key: string }> {
  const entries: Array<Omit<P, 'key'> & { key: string }> = [];
  Children.forEach(children, (child) => {
    if (isValidElement<P>(child)) {
      entries.push({ ...child.props, key: String(child.key ?? entries.length) });
    }
  });
  return entries;
}

/** What has been open so far: a panel is drawn when it opens for the first time. */
export function useOpened(active: readonly string[]): ReadonlySet<string> {
  const opened = useRef(new Set<string>()).current;
  active.forEach((key) => opened.add(key));
  return opened;
}
