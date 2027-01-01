import { fileURLToPath } from 'node:url';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  esbuild: {
    jsx: 'automatic',
  },
  resolve: {
    dedupe: ['react', 'react-dom'],
    // Same source resolution as the console host, so shared contracts are never stale builds.
    alias: {
      '@brix-sdk/runtime-sdk-react': fileURLToPath(
        new URL('../../../../runtime-sdk/runtime-sdk-react/src/index.ts', import.meta.url),
      ),
      '@brix-sdk/runtime-sdk-api-web': fileURLToPath(
        new URL('../../../../runtime-sdk/runtime-sdk-api-web/src/index.ts', import.meta.url),
      ),
      // The copy that Node gives to MUI in a test, as in the adapter's own configuration.
      '@emotion/react': fileURLToPath(new URL(
        '../../../../infra-adapters/packages/web/infra-adapter-ui-mui/node_modules/@emotion/react/dist/emotion-react.development.cjs.mjs',
        import.meta.url,
      )),
    },
  },
  test: {
    globals: true,
    environment: 'jsdom',
    include: ['src/**/*.test.ts', 'src/**/*.test.tsx'],
    setupFiles: ['src/test-setup.ts'],
    // jsdom works out the styles of MUI for each look by role; a walk through a page takes seconds on a busy machine.
    testTimeout: 30_000,
  },
});
