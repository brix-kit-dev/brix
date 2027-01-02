/**
 * @file Hosted login pages
 * @description Identifier, password and TOTP steps of the staff login, the same steps for an
 * invitation link and for somebody who confirms who they are before a sensitive operation (root
 * BRX-RS-SECURITY-015), the setup of an invitee's account, plus the result and error pages; and the login of the platform's administrators, which shares nothing with the staff's but
 * the look. Credentials are only ever entered here (root BRX-RS-UI-018, identity-auth IA-2).
 */

import { useEffect, useMemo, useState, type CSSProperties, type KeyboardEvent } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { useHostedLogin, type HostedLoginViewModel, type LoginPurpose } from '../hooks/useHostedLogin';
import type { HostedLoginRepository } from '../repositories/HostedLoginRepository';
import type { HostedSetupRepository } from '../repositories/HostedSetupRepository';
import { renderQrCode, type QrCodeRenderer } from '../qrCode';
import { hostedLoginTokens } from '../theme';
import { Frame, primaryButtonStyle } from './Frame';
import { HostedSetupFlow } from './HostedSetupFlow';
import { PlatformPages, type PlatformServices } from './PlatformPages';
import { VerifiedPage } from './VerifiedPage';

export interface HostedLoginAppProps {
  readonly repository: HostedLoginRepository;
  readonly setupRepository: HostedSetupRepository;
  readonly platform: PlatformServices;
  readonly location: Pick<Location, 'pathname' | 'search' | 'origin'>;
  readonly navigate: (url: string) => void;
  /** One-time token of a setup or invitation link, already removed from the address bar. */
  readonly linkToken?: string | null;
  readonly qrCode?: QrCodeRenderer;
}

/** On top of the password field, at its end. */
const PASSWORD_TOGGLE_PLACE: CSSProperties = { position: 'absolute', right: 10, top: 6 };

const PASSWORD_TOGGLE_STYLE: CSSProperties = {
  width: 36,
  minWidth: 36,
  height: 36,
  minHeight: 36,
  padding: 0,
  borderRadius: '50%',
  color: hostedLoginTokens.colors.text.secondary,
};

const RESULT_STEPS = new Set([
  'no-tenant', 'password-change-required', 'mfa-setup-required', 'invitation-setup-required',
]);
const LOGIN_ERRORS = new Set([
  'login_expired', 'token_exchange_failed', 'context_unavailable', 'access_denied', 'temporarily_unavailable',
]);
const INVITATION_ERRORS = new Set([
  'invitation_invalid', 'invitation_taken', 'invitation_quota', 'invitation_mismatch', 'invitation_not_eligible',
  'invitation_already_member', 'invitation_tenant_closed', 'too_many_attempts', 'reopen_link',
]);
const NOT_CONFIRMED = new Set(['not_signed_in', 'session_changed', 'too_many_attempts']);
/** Whoever reads these may be in the tenant already. */
const SIGN_IN_INSTEAD = new Set(['invitation_invalid', 'invitation_already_member']);

export function HostedLoginApp(props: HostedLoginAppProps) {
  const { ThemeProvider } = useUI();
  return <ThemeProvider theme="light"><Page {...props} /></ThemeProvider>;
}

function Page({
  repository, setupRepository, platform, location, navigate, linkToken = null, qrCode = renderQrCode,
}: HostedLoginAppProps) {
  const reason = new URLSearchParams(location.search).get('reason') ?? '';
  const loginError = LOGIN_ERRORS.has(reason) ? reason : 'default';
  if (location.pathname.startsWith('/auth/platform/')) {
    return <PlatformPages services={platform} location={location} navigate={navigate} linkToken={linkToken}
      loginError={loginError} />;
  }
  if (location.pathname.startsWith('/auth/error')) {
    return <LoginErrorPage reason={loginError} />;
  }
  if (location.pathname.startsWith('/auth/signed-out')) {
    return <SignedOutPage />;
  }
  if (location.pathname.startsWith('/auth/setup')) {
    return <HostedSetupFlow repository={setupRepository} token={linkToken} qrCode={qrCode} />;
  }
  if (location.pathname.startsWith('/auth/invitation')) {
    return <LoginFlow repository={repository} navigate={navigate} origin={location.origin}
      purpose={{ kind: 'invitation', token: linkToken }} />;
  }
  if (location.pathname.startsWith('/auth/verified')) {
    return <VerifiedPage texts="verified" />;
  }
  if (location.pathname.startsWith('/auth/verify')) {
    return <LoginFlow repository={repository} navigate={navigate} origin={location.origin}
      purpose={{ kind: 'confirmation' }} />;
  }
  return <LoginFlow repository={repository} navigate={navigate} origin={location.origin} />;
}

function LoginFlow({ repository, navigate, origin, purpose }: {
  readonly repository: HostedLoginRepository;
  readonly navigate: (url: string) => void;
  readonly origin: string;
  readonly purpose?: LoginPurpose;
}) {
  const model = useHostedLogin(repository, navigate, origin, purpose);
  const { Spin } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  if (model.step === 'loading' || model.step === 'done') {
    return <Frame title={purpose ? t(`${purposeTexts(model)}.title`) : undefined}><Spin /></Frame>;
  }
  if (model.step === 'not-confirmed') {
    return <NotConfirmedPage reason={NOT_CONFIRMED.has(model.error ?? '') ? model.error ?? '' : 'default'} />;
  }
  if (model.step === 'invitation-invalid') {
    return <InvitationErrorPage reason={INVITATION_ERRORS.has(model.error ?? '') ? model.error ?? '' : 'default'}
      navigate={navigate} />;
  }
  if (RESULT_STEPS.has(model.step)) {
    return <ResultStep model={model} />;
  }
  if (model.step === 'select-tenant') {
    return <SelectTenantStep model={model} />;
  }
  return <CredentialStep model={model} />;
}

/** What the page says these steps are for. Until it is known whose the invitation is, the words that fit everybody. */
function purposeTexts({ confirming, invitation }: HostedLoginViewModel): string {
  if (confirming) {
    return 'verify';
  }
  return invitation?.kind === 'FIRST_OWNER' ? 'invitation.firstOwner' : 'invitation.member';
}

function SelectTenantStep({ model }: { readonly model: HostedLoginViewModel }) {
  const { Stack, Typography, Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame>
      <Stack spacing={16}>
        {model.identifier ? <Typography variant="body2" color="textSecondary">{model.identifier}</Typography> : null}
        <Typography variant="subtitle1">{t('select.title')}</Typography>
        {model.error ? <Alert severity="error">{t(`error.${model.error}`, t('error.unavailable'))}</Alert> : null}
        {model.options.map((option) => (
          <Button
            key={option.ticket}
            variant="secondary"
            size="large"
            fullWidth
            disabled={model.submitting}
            onClick={() => void model.select(option.ticket)}
          >
            {option.tenantName}（{t(`memberType.${option.memberType}`, option.memberType)}）
          </Button>
        ))}
        <Button variant="text" fullWidth disabled={model.submitting} onClick={() => void model.signOut()}>
          {t('account.switch')}
        </Button>
      </Stack>
    </Frame>
  );
}

function CredentialStep({ model }: { readonly model: HostedLoginViewModel }) {
  const { Stack, Typography, Input, Button, Alert, Icon, Tooltip } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [value, setValue] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const step = model.step as 'identify' | 'password' | 'totp';
  const field = useMemo(() => ({
    identify: { type: 'email' as const, autoComplete: 'username', name: 'username', icon: 'person' },
    password: { type: 'password' as const, autoComplete: 'current-password', name: 'password', icon: 'lock' },
    totp: { type: 'text' as const, autoComplete: 'one-time-code', name: 'one-time-code', icon: 'security' },
  })[step], [step]);
  const toggleLabel = t(showPassword ? 'password.hide' : 'password.show');
  const hasPurpose = model.confirming || model.invitation !== null;
  // Nobody has entered an email to confirm who they are, and nobody signs in with the password alone.
  const ownError = model.confirming && (model.error === 'invalid_credentials' || model.error === 'step_expired');
  useEffect(() => {
    // A password shown once starts hidden again at the next attempt.
    setShowPassword(false);
  }, [step]);

  const submit = async () => {
    if (!value.trim() || model.submitting) {
      return;
    }
    const entered = value;
    if (step !== 'identify') {
      // Credentials stay in this field only until they are sent.
      setValue('');
    }
    if (step === 'identify') {
      await model.identify(entered);
      setValue('');
    } else if (step === 'password') {
      await model.password(entered);
    } else {
      await model.totp(entered);
    }
  };
  const onKeyDown = (event: KeyboardEvent<HTMLInputElement | HTMLTextAreaElement>) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      void submit();
    }
  };

  return (
    <Frame title={hasPurpose ? t(`${purposeTexts(model)}.title`) : undefined}
      subtitle={hasPurpose ? t(`${purposeTexts(model)}.subtitle`) : undefined}>
      <Stack spacing={16}>
        {model.invitation ? <Typography variant="subtitle1">{model.invitation.tenantName}</Typography> : null}
        {model.identifier && step !== 'identify' ? (
          <Typography variant="body2" color="textSecondary">{model.identifier}</Typography>
        ) : null}
        {step === 'totp' ? <Typography variant="body2">{t('totp.hint')}</Typography> : null}
        {model.error ? (
          <Alert severity="error">
            {t(`${ownError ? 'verify.' : ''}error.${model.error}`, t('error.unavailable'))}
          </Alert>
        ) : null}
        <div style={{ position: 'relative' }}>
          <Input
            key={step}
            type={step === 'password' && showPassword ? 'text' : field.type}
            name={field.name}
            autoComplete={field.autoComplete}
            label={t(`${step}.label`)}
            placeholder={t(`${step}.placeholder`)}
            value={value}
            autoFocus
            fullWidth
            required
            size="large"
            startAdornment={field.icon}
            maxLength={step === 'totp' ? 8 : 254}
            disabled={model.submitting}
            onChange={(event) => setValue(event.target.value)}
            onKeyDown={onKeyDown}
          />
          {step === 'password' ? (
            <div style={PASSWORD_TOGGLE_PLACE}>
              <Tooltip title={toggleLabel}>
                <Button
                  variant="text"
                  disabled={model.submitting}
                  onClick={() => setShowPassword((shown) => !shown)}
                  style={PASSWORD_TOGGLE_STYLE}
                >
                  <Icon name={showPassword ? 'visibility_off' : 'visibility'} size={22} aria-label={toggleLabel} />
                </Button>
              </Tooltip>
            </div>
          ) : null}
        </div>
        <Button variant="primary" fullWidth loading={model.submitting} disabled={!value.trim()}
          style={primaryButtonStyle} onClick={() => void submit()}>
          {t(model.confirming && step === 'password' ? 'verify.password.submit' : `${step}.submit`)}
        </Button>
        {/* An invitation is for the invited email only, and a confirmation for whoever is signed in. */}
        {step !== 'identify' && !hasPurpose ? (
          <Button variant="text" fullWidth disabled={model.submitting} onClick={() => void model.restart()}>
            {t('account.switch')}
          </Button>
        ) : null}
      </Stack>
    </Frame>
  );
}

function ResultStep({ model }: { readonly model: HostedLoginViewModel }) {
  const { Stack, Typography, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const hasPurpose = model.confirming || model.invitation !== null;
  return (
    <Frame title={hasPurpose ? t(`${purposeTexts(model)}.title`) : undefined}>
      <Stack spacing={16}>
        <Typography variant="h6">{t(`result.${model.step}.title`)}</Typography>
        {model.invitation ? <Typography variant="body2" color="textSecondary">{model.invitation.inviteeEmail}</Typography> : null}
        <Typography variant="body2">{t(`result.${model.step}.body`)}</Typography>
        {hasPurpose ? null : (
          <Button variant="secondary" fullWidth disabled={model.submitting} onClick={() => void model.signOut()}>
            {t('account.switch')}
          </Button>
        )}
      </Stack>
    </Frame>
  );
}

/** Without a button: what is left to do is in the console, whose window this one lies over. */
function NotConfirmedPage({ reason }: { readonly reason: string }) {
  const { Typography } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={t('verify.title')}>
      <div role="alert">
        <Typography variant="body2">{t(`verify.refused.${reason}`)}</Typography>
      </div>
    </Frame>
  );
}

function InvitationErrorPage({ reason, navigate }: {
  readonly reason: string;
  readonly navigate: (url: string) => void;
}) {
  const { Stack, Typography, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={t('invitationError.title')}>
      <Stack spacing={16}>
        <Typography variant="body2">{t(`invitationError.${reason}`)}</Typography>
        {SIGN_IN_INSTEAD.has(reason) ? (
          <Button variant="secondary" fullWidth onClick={() => navigate('/bff/login')}>{t('password.submit')}</Button>
        ) : null}
      </Stack>
    </Frame>
  );
}

function LoginErrorPage({ reason }: { readonly reason: string }) {
  const { Stack, Typography, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={t('loginError.title')}>
      <Stack spacing={16}>
        <Typography variant="body2">{t(`loginError.${reason}`)}</Typography>
        <Button variant="primary" fullWidth style={primaryButtonStyle} onClick={() => window.location.assign('/bff/login')}>
          {t('loginError.retry')}
        </Button>
      </Stack>
    </Frame>
  );
}

function SignedOutPage() {
  const { Stack, Typography } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Frame title={t('signedOut.title')}>
      <Stack spacing={16}>
        <Typography variant="body2">{t('signedOut.body')}</Typography>
      </Stack>
    </Frame>
  );
}
