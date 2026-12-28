/**
 * @file Login of the platform's administrators
 * @description One button: a passkey is all it takes (identity-auth BRX-IA-FLOW-001, super-admin
 * BRX-SA-AUTH-003). The page asks nobody who they are, and it leads to no other login
 * (BRX-IA-FLOW-005); whoever has no passkey left goes to the recovery. Who has only one is reminded of the
 * second at every login, and may pass it over.
 */

import { useCallback, useState } from 'react';
import { useI18n, useSubmitGuard, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { isSameOrigin } from '../hooks/useHostedLogin';
import type { AskPasskey, PasskeyFailure } from '../passkey';
import {
  signInWithPasskey,
  type PlatformLoginError,
  type PlatformLoginRepository,
} from '../repositories/PlatformLoginRepository';
import { Frame, primaryButtonStyle } from './Frame';

export function PlatformLoginPage({ repository, askPasskey, navigate, origin, registerAnother }: {
  readonly repository: PlatformLoginRepository;
  readonly askPasskey: AskPasskey;
  readonly navigate: (url: string) => void;
  readonly origin: string;
  /** Registers a second passkey before the browser goes on to that address. */
  readonly registerAnother: (continueUrl: string) => void;
}) {
  const { Stack, Typography, Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [error, setError] = useState<PlatformLoginError | PasskeyFailure | null>(null);
  const [leaving, setLeaving] = useState(false);
  const [reminder, setReminder] = useState<string | null>(null);
  const { submitting, guard } = useSubmitGuard();

  const signIn = useCallback(() => guard(async () => {
    setError(null);
    const result = await signInWithPasskey(repository, askPasskey);
    if (typeof result === 'string') {
      setError(result);
    } else if (!isSameOrigin(result.continueUrl, origin)) {
      setError('unavailable');
    } else if (result.onlyPasskey) {
      setReminder(result.continueUrl);
    } else {
      setLeaving(true);
      navigate(result.continueUrl);
    }
  }), [guard, repository, askPasskey, navigate, origin]);

  const busy = submitting || leaving;
  if (reminder) {
    return (
      <Frame title={t('platform.reminder.title')} consoleName={t('platform.console')}>
        <Stack spacing={16}>
          <div role="status">
            <Typography variant="body2">{t('platform.reminder.body')}</Typography>
          </div>
          <Button variant="primary" fullWidth disabled={leaving} style={primaryButtonStyle}
            onClick={() => registerAnother(reminder)}>
            {t('platform.reminder.add')}
          </Button>
          <Button variant="text" fullWidth disabled={leaving} onClick={() => {
            setLeaving(true);
            navigate(reminder);
          }}>
            {t('platform.reminder.later')}
          </Button>
        </Stack>
      </Frame>
    );
  }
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
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <SignInAgain title={t('loginError.title')} navigate={navigate}
      text={t(`platform.loginError.${reason}`, t(`loginError.${reason}`))} />
  );
}

export function PlatformSignedOutPage({ navigate }: { readonly navigate: (url: string) => void }) {
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return <SignInAgain title={t('signedOut.title')} text={t('signedOut.body')} navigate={navigate} />;
}

function SignInAgain({ title, text, navigate }: {
  readonly title: string;
  readonly text: string;
  readonly navigate: (url: string) => void;
}) {
  const { Stack, Typography, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={title} consoleName={t('platform.console')}>
      <Stack spacing={16}>
        <Typography variant="body2">{text}</Typography>
        <Button variant="primary" fullWidth style={primaryButtonStyle} onClick={() => navigate('/bff/platform/login')}>
          {t('loginError.retry')}
        </Button>
      </Stack>
    </Frame>
  );
}
