import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { RuntimeContextProvider } from '@brix-sdk/runtime-sdk-react';
import { HostedLoginApp } from './pages/HostedLoginApp';
import { createHostedLoginRepository } from './repositories/HostedLoginRepository';
import { createHostedSetupRepository } from './repositories/HostedSetupRepository';
import { createPlatformAccountRepository } from './repositories/PlatformAccountRepository';
import { createPlatformLoginRepository } from './repositories/PlatformLoginRepository';
import { createPlatformRecoveryRepository } from './repositories/PlatformRecoveryRepository';
import { createPlatformSetupRepository } from './repositories/PlatformSetupRepository';
import { createHostedLoginRuntime } from './runtime';
import { readLinkToken, takeLinkToken } from './linkToken';
import { askPasskey, createPasskey } from './passkey';
import './styles.css';

// Before anything renders: the one-time token of a setup or invitation link moves from the URL
// fragment into memory and leaves the address bar and history (frontend BRX-FE-ROUTE-004).
const linkToken = takeLinkToken(window.location, window.history);
// A link that is put into the address bar of an open page loads nothing by itself: only the fragment is new.
window.addEventListener('hashchange', () => {
  if (readLinkToken(window.location.hash)) {
    window.location.reload();
  }
});

const root = document.getElementById('root');
if (root) {
  createRoot(root).render(
    <StrictMode>
      <RuntimeContextProvider value={createHostedLoginRuntime(navigator.languages ?? [navigator.language])}>
        <HostedLoginApp
          repository={createHostedLoginRepository()}
          setupRepository={createHostedSetupRepository()}
          platform={{
            account: createPlatformAccountRepository(),
            login: createPlatformLoginRepository(),
            recovery: createPlatformRecoveryRepository(),
            setup: createPlatformSetupRepository(),
            askPasskey,
            createPasskey,
          }}
          location={window.location}
          navigate={(url) => window.location.assign(url)}
          linkToken={linkToken}
        />
      </RuntimeContextProvider>
    </StrictMode>,
  );
}
