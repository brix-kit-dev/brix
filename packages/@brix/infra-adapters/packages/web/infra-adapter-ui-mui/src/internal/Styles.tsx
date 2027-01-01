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
import type { FC, ReactNode } from 'react';
import createCache, { type EmotionCache } from '@emotion/cache';
import { CacheProvider } from '@emotion/react';

let cache: EmotionCache | undefined;

/** MUI writes its styles while the page runs. A page whose Content-Security-Policy names a nonce takes only those that have it. */
export function setStyleNonce(nonce: string): void {
  cache = createCache({ key: 'css', nonce });
}

/** Around everything that the adapter draws by itself: the page below the theme, and each message beside it. */
export const Styles: FC<{ children: ReactNode }> = ({ children }) => (
  cache ? <CacheProvider value={cache}>{children}</CacheProvider> : <>{children}</>
);
