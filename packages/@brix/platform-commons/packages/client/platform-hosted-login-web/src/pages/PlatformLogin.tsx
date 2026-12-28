/**
 * @file Login of the platform's administrators
 * @description One button: a passkey is all it takes (identity-auth BRX-IA-FLOW-001, super-admin
 * BRX-SA-AUTH-003). The page asks nobody who they are, and it leads to no other login
 * (BRX-IA-FLOW-005); whoever has no passkey left goes to the recovery.
 */

import { useCallback, useState } from 'react';
import { useI18n, useSubmitGuard, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { isSameOrigin } from '../hooks/useHostedLogin';
import type { AskPasskey, PasskeyFailure } from '../passkey';
import type { PlatformLoginError, PlatformLoginRepository } from '../repositories/PlatformLoginRepository';
import { Frame, primaryButtonStyle } from './Frame';

export function PlatformLoginPage({ repository, askPasskey, navigate, origin }: {
  readonly repository: PlatformLoginRepository;
  readonly askPasskey: AskPasskey;
  readonly navigate: (url: string) => void;
  readonly origin: string;
}) {
  const { Stack, Typography, Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [error, setError] = useState<PlatformLoginError | PasskeyFailure | null>(null);
  const [leaving, setLeaving] = useState(false);
  const { submitting, guard } = useSubmitGuard();

  const signIn = useCallback(() => guard(async () => {
    setError(null);
    const request = await repository.challenge();
    if (typeof request === 'string') {
      setError(request);
      return;
    }
    const answer = await askPasskey(request);
    if (typeof answer === 'string') {
      setError(answer);
      return;
    }
    const result = await repository.signIn(answer);
    if (typeof result === 'string') {
      setError(result);
    } else if (isSameOrigin(result.continueUrl, origin)) {
      setLeaving(true);
      navigate(result.continueUrl);
    } else {
      setError('unavailable');
    }
  }), [guard, repository, askPasskey, navigate, origin]);

  const busy = submitting || leaving;
  return (
    <Frame title={t('platform.title')} subtitle={t('platform.subtitle')} consoleName={t('platform.console')}>
      <Stack spacing={16}>
        {error ? <Alert severity="error">{t(`platform.error.${error}`)}</Alert> : null}
        <Button variant="primary" fullWidth loading={busy} disabled={busy} style={primaryButtonStyle}
          onClick={() => void signIn()}>
          {t('platform.signIn')}
        </Button>
        <Typography variant="body2" color="textSecondary">{t('platform.hint')}</Typography>
        <Button variant="text" fullWidth disabled={busy} onClick={() => navigate('/auth/platform/recovery')}>
          {t('platform.recover')}
        </Button>
      </Stack>
    </Frame>
  );
}

export function PlatformLoginErrorPage({ reason, navigate }: {
  readonly reason: string;
  readonly navigate: (url: string) => void;
}) {
  const { Stack, Typography, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={t('loginError.title')} consoleName={t('platform.console')}>
      <Stack spacing={16}>
        <Typography variant="body2">{t(`platform.loginError.${reason}`, t(`loginError.${reason}`))}</Typography>
        <Button variant="primary" fullWidth style={primaryButtonStyle} onClick={() => navigate('/bff/platform/login')}>
          {t('loginError.retry')}
        </Button>
      </Stack>
    </Frame>
  );
}
