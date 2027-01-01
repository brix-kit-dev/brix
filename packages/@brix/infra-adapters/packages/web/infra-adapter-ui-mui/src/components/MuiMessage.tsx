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
import { createRoot } from 'react-dom/client';
import Alert from '@mui/material/Alert';
import CircularProgress from '@mui/material/CircularProgress';
import IconButton from '@mui/material/IconButton';
import Snackbar from '@mui/material/Snackbar';
import { ThemeProvider } from '@mui/material/styles';
import CloseIcon from '@mui/icons-material/Close';
import type { MessageAPI, MessageDestroy, MessageOptions, MessageType } from '@brix-sdk/runtime-sdk-api-web';
import { Styles } from '../internal/Styles';
import { createMuiTheme, getMuiThemeMode, getMuiThemeTokens } from '../theme/MuiThemeProvider';

/** What takes away the message of a key. */
const shown = new Map<string, MessageDestroy>();
let count = 0;
let area: HTMLElement | undefined;

/** The messages lie below each other at the top of the page, over everything, and let a press between them through. */
function messageArea(): HTMLElement {
  if (!area?.isConnected) {
    area = document.createElement('div');
    area.style.cssText = 'position:fixed;top:24px;left:16px;right:16px;z-index:9999;display:flex;flex-direction:column;'
      + 'align-items:center;gap:8px;pointer-events:none';
    document.body.appendChild(area);
  }
  return area;
}

/** A message is not a part of the page's tree, so that it may come from anywhere; it takes the page's theme along. */
function show(type: MessageType, given: MessageOptions | string): MessageDestroy {
  const {
    content,
    duration = type === 'loading' ? 0 : 3000,
    closable = false,
    key = `message-${++count}`,
    onClose,
  } = typeof given === 'string' ? { content: given } : given;
  shown.get(key)?.();

  const place = messageArea().appendChild(document.createElement('div'));
  place.style.cssText = 'pointer-events:auto;max-width:100%';
  const root = createRoot(place);
  const destroy: MessageDestroy = () => {
    if (shown.get(key) === destroy) {
      shown.delete(key);
      root.unmount();
      place.remove();
    }
  };
  const close = (): void => {
    destroy();
    onClose?.();
  };
  shown.set(key, destroy);

  root.render(
    <Styles>
      <ThemeProvider theme={createMuiTheme(getMuiThemeTokens(), getMuiThemeMode())}>
        <Snackbar
          open
          autoHideDuration={duration > 0 ? duration : null}
          onClose={(_event, reason) => {
            if (reason === 'timeout') {
              close();
            }
          }}
          sx={{ position: 'static', transform: 'none' }}
        >
          <Alert
            severity={type === 'loading' ? 'info' : type}
            variant="filled"
            icon={type === 'loading' ? <CircularProgress size={20} color="inherit" aria-hidden /> : undefined}
            action={closable ? (
              <IconButton size="small" color="inherit" aria-label="Close" onClick={close}>
                <CloseIcon fontSize="small" />
              </IconButton>
            ) : undefined}
            sx={{ minWidth: 200, boxShadow: 3, overflowWrap: 'anywhere' }}
          >
            {content}
          </Alert>
        </Snackbar>
      </ThemeProvider>
    </Styles>,
  );
  return destroy;
}

function destroyAll(): void {
  [...shown.values()].forEach((destroy) => destroy());
}

export const muiMessageAPI: MessageAPI = {
  success: (options) => show('success', options),
  error: (options) => show('error', options),
  warning: (options) => show('warning', options),
  info: (options) => show('info', options),
  loading: (options) => show('loading', options),
  destroy: (key) => (key ? shown.get(key)?.() : destroyAll()),
  destroyAll,
};

export default muiMessageAPI;
