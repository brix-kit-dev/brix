/**
 * @file Recovery of a platform administrator
 * @description Whoever has none of their passkeys left types the registered mail address and one recovery
 * code, and gets a setup link by mail (identity-auth BRX-IA-RECOVERY-001). The setup page asks for the same
 * code again. Nobody is signed in here.
 */

import { useState, type FormEvent } from 'react';
import { useI18n, useSubmitGuard, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import type { PlatformRecoveryError, PlatformRecoveryRepository } from '../repositories/PlatformRecoveryRepository';
import { Frame, primaryButtonStyle } from './Frame';
import { StepHeading } from './PlatformCredentials';
import { RecoveryCodeInput, recoveryCodeForm } from './RecoveryCodeInput';

const MAX_EMAIL_LENGTH = 254;

export function PlatformRecoveryPage({ repository, navigate }: {
  readonly repository: PlatformRecoveryRepository;
  readonly navigate: (url: string) => void;
}) {
  const { Stack, Typography, Input, Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [email, setEmail] = useState('');
  const [code, setCode] = useState('');
  const [error, setError] = useState<PlatformRecoveryError | null>(null);
  const [sent, setSent] = useState(false);
  const { submitting, guard } = useSubmitGuard();
  const complete = Boolean(email.trim() && code.trim());

  const send = (event: FormEvent) => {
    event.preventDefault();
    if (complete) {
      void guard(async () => {
        setError(null);
        const failure = await repository.sendLink(email.trim(), code.trim());
        setError(failure);
        if (!failure) {
          setCode('');
          setSent(true);
        }
      });
    }
  };
  const back = (
    <Button variant="text" fullWidth disabled={submitting} onClick={() => navigate('/bff/platform/login')}>
      {t('platform.recovery.back')}
    </Button>
  );

  if (sent) {
    return (
      <Frame title={t('platform.recovery.title')} consoleName={t('platform.console')}>
        <Stack spacing={16}>
          <StepHeading>{t('platform.recovery.sent.title')}</StepHeading>
          <Typography variant="body2">{t('platform.recovery.sent.body')}</Typography>
          <Typography variant="body2" color="textSecondary">{t('platform.recovery.sent.missing')}</Typography>
          {back}
        </Stack>
      </Frame>
    );
  }
  return (
    <Frame title={t('platform.recovery.title')} subtitle={t('platform.recovery.subtitle')}
      consoleName={t('platform.console')}>
      <form onSubmit={send} {...recoveryCodeForm}>
        <Stack spacing={16}>
          {error ? (
            <Alert severity="error">{t(`platform.recovery.error.${error}`, t(`platform.error.${error}`))}</Alert>
          ) : null}
          <Input type="email" name="email" autoComplete="email" label={t('platform.recovery.email')} value={email}
            autoFocus fullWidth required size="large" maxLength={MAX_EMAIL_LENGTH} disabled={submitting}
            onChange={(event) => setEmail(event.target.value)} />
          <RecoveryCodeInput value={code} disabled={submitting} onChange={setCode}
            helperText={t('platform.recovery.code.help')} />
          <Button type="submit" variant="primary" fullWidth loading={submitting} disabled={!complete}
            style={primaryButtonStyle}>
            {t('platform.recovery.submit')}
          </Button>
          {back}
        </Stack>
      </form>
    </Frame>
  );
}
