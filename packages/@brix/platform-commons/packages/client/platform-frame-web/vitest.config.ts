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
import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';

const source = (path: string): string => fileURLToPath(new URL(path, import.meta.url));

export default defineConfig({
  esbuild: {
    jsx: 'automatic',
  },
  resolve: {
    dedupe: ['react', 'react-dom'],
    // Same source resolution as the console host, so shared contracts are never stale builds.
    alias: {
      '@brix-sdk/runtime-sdk-react': source('../../../../runtime-sdk/runtime-sdk-react/src/index.ts'),
      '@brix-sdk/runtime-sdk-api-web': source('../../../../runtime-sdk/runtime-sdk-api-web/src/index.ts'),
      // The copy that Node gives to MUI in a test, as in the adapter's own configuration.
      '@emotion/react': source(
        '../../../../infra-adapters/packages/web/infra-adapter-ui-mui/node_modules/@emotion/react/dist/emotion-react.development.cjs.mjs',
      ),
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    include: ['src/**/*.test.ts', 'src/**/*.test.tsx'],
    // jsdom works out the styles of MUI for each look by role; that takes seconds on a busy machine.
    testTimeout: 30_000,
  },
});
