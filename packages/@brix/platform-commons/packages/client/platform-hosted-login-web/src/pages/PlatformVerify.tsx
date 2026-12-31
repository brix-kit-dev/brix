/**
 * @file The small window that confirms who is signed in
 * @description Before a sensitive operation the platform console asks an administrator to use their passkey once more
 * (root BRX-RS-SECURITY-015, super-admin BRX-SA-AUTH-007). It opens these pages in a window of their own, so its own
 * page stays as it is, with everything that was typed there. The passkey is judged as at a login; the console's session
 * is a new one afterwards, which the console reads when this window is closed. Nothing is passed to it from here.
 */

import { useCallback, useEffect, useState } from 'react';
import { useI18n, useSubmitGuard, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import type { AskPasskey, PasskeyFailure } from '../passkey';
import {
  signInWithPasskey,
  type PlatformLoginError,
  type PlatformLoginRepository,
} from '../repositories/PlatformLoginRepository';
import { Frame, primaryButtonStyle } from './Frame';

/** Opens the console's session for the login that was just made, and ends at the page that closes the window. */
const NEW_SESSION_URL = '/bff/platform/login?returnTo=/auth/platform/verified';

export function PlatformVerifyPage({ repository, askPasskey, navigate }: {
  readonly repository: PlatformLoginRepository;
  readonly askPasskey: AskPasskey;
  readonly navigate: (url: string) => void;
}) {
  const { Stack, Typography, Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [error, setError] = useState<PlatformLoginError | PasskeyFailure | null>(null);
  const [leaving, setLeaving] = useState(false);
  const { submitting, guard } = useSubmitGuard();

  const confirm = useCallback(() => guard(async () => {
    setError(null);
    const result = await signInWithPasskey(repository, askPasskey);
    if (typeof result === 'string') {
      setError(result);
    } else {
      setLeaving(true);
      navigate(NEW_SESSION_URL);
    }
  }), [guard, repository, askPasskey, navigate]);

  const busy = submitting || leaving;
  return (
    <Frame title={t('platform.account.verify.title')} subtitle={t('platform.verify.subtitle')}
      consoleName={t('platform.console')}>
      <Stack spacing={16}>
        {error ? <Alert severity="error">{t(`platform.error.${error}`)}</Alert> : null}
        <Button variant="primary" fullWidth loading={busy} disabled={busy} style={primaryButtonStyle}
          onClick={() => void confirm()}>
          {t('platform.account.verify.submit')}
        </Button>
        <Typography variant="body2" color="textSecondary">{t('platform.verify.hint')}</Typography>
      </Stack>
    </Frame>
  );
}

export function PlatformVerifiedPage() {
  const { Typography } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  useEffect(() => {
    // A browser closes only a window that a page has opened; for any other the text below says what to do.
    window.close();
  }, []);
  return (
    <Frame title={t('platform.verified.title')} consoleName={t('platform.console')}>
      <div role="status">
        <Typography variant="body2">{t('platform.verified.body')}</Typography>
      </div>
    </Frame>
  );
}
