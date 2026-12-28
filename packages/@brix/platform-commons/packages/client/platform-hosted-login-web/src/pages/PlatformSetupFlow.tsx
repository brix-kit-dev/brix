/**
 * @file Setup of the platform's administrators
 * @description An administrator with a setup link registers one passkey or two and stores the recovery
 * codes, for the first time or again (identity-auth BRX-IA-ONBOARD-001, BRX-IA-RECOVERY-001). Whoever asked
 * for the link with a recovery code gives that code again first. Nothing is set up before the last button,
 * and then everything at once.
 */

import { useState, type FormEvent, type ReactNode } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { usePlatformSetup, type PlatformSetupViewModel } from '../hooks/usePlatformSetup';
import type { CreatePasskey } from '../passkey';
import type { PlatformSetupRepository } from '../repositories/PlatformSetupRepository';
import { hostedLoginTokens as tokens } from '../theme';
import { NewPasskeyForm, NewRecoveryCodes, StepHeading, panelStyle } from './PlatformCredentials';
import { RecoveryCodeInput, recoveryCodeForm } from './RecoveryCodeInput';
import {
  SetupAccount,
  SetupNotice,
  SetupPage,
  SetupSteps,
  setupHeadingStyle,
  setupSmallTextStyle,
} from './SetupLayout';

const MAX_PASSKEYS = 2;

export function PlatformSetupFlow({ repository, createPasskey, token, navigate }: {
  readonly repository: PlatformSetupRepository;
  readonly createPasskey: CreatePasskey;
  readonly token: string | null;
  readonly navigate: (url: string) => void;
}) {
  const model = usePlatformSetup(repository, createPasskey, token);
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <SetupPage title={t('platform.setup.title')}
      subtitle={t(model.firstSetup ? 'platform.setup.subtitle' : 'platform.setup.again')}>
      <Step model={model} signIn={() => navigate('/bff/platform/login')} />
    </SetupPage>
  );
}

function Step({ model, signIn }: { readonly model: PlatformSetupViewModel; readonly signIn: () => void }) {
  const { Spin } = useUI();
  switch (model.view) {
    case 'loading':
      return <div style={{ minHeight: 220, display: 'grid', placeItems: 'center' }}><Spin /></div>;
    case 'code':
      return <CodeStep model={model} />;
    case 'passkeys':
      return <Progress model={model}><PasskeyStep key={model.passkeys.length} model={model} /></Progress>;
    case 'codes':
      return <Progress model={model}><CodesStep key={model.codes[0]} model={model} /></Progress>;
    case 'done':
      return <DoneStep model={model} signIn={signIn} />;
    default:
      return <Ended model={model} signIn={signIn} />;
  }
}

function Progress({ model, children }: { readonly model: PlatformSetupViewModel; readonly children: ReactNode }) {
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const codes = model.view === 'codes';
  return (
    <div style={{ display: 'grid', gap: tokens.space.xl }}>
      <SetupSteps label={t('setup.progress')} items={[
        { label: t('platform.setup.step.passkeys'), state: codes ? 'done' : 'current' },
        { label: t('platform.setup.step.codes'), state: codes ? 'current' : 'pending' },
        { label: t('setup.step.complete'), state: 'pending' },
      ]} />
      <SetupAccount email={model.email} />
      {children}
    </div>
  );
}

/** Before the setup itself: whoever only reads the mailbox does not have the code. */
function CodeStep({ model }: { readonly model: PlatformSetupViewModel }) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [code, setCode] = useState('');
  const confirm = (event: FormEvent) => {
    event.preventDefault();
    if (code.trim()) {
      void model.confirm(code.trim());
    }
  };
  return (
    <div style={{ display: 'grid', gap: tokens.space.xl }}>
      <SetupAccount email={model.email} />
      <form className="hosted-setup-panel" style={panelStyle} onSubmit={confirm} {...recoveryCodeForm}>
        <h2 style={setupHeadingStyle}>{t('platform.setup.code.title')}</h2>
        <StepError model={model} />
        <RecoveryCodeInput value={code} disabled={model.submitting} autoFocus onChange={setCode}
          helperText={t('platform.setup.code.help')} />
        <div>
          <Button type="submit" loading={model.submitting} disabled={!code.trim()}>
            {t('platform.setup.passkey.next')}
          </Button>
        </div>
      </form>
    </div>
  );
}

function PasskeyStep({ model }: { readonly model: PlatformSetupViewModel }) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const made = model.passkeys.length;
  const enough = made >= MAX_PASSKEYS;
  const text = made === 0 ? 'first' : enough ? 'enough' : 'second';
  const goOn = made > 0 ? (
    <Button variant={enough ? 'primary' : 'secondary'} disabled={model.submitting}
      onClick={() => void model.showCodes()}>
      {t(enough ? 'platform.setup.passkey.next' : 'platform.setup.passkey.skip')}
    </Button>
  ) : null;

  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <StepHeading>{t(`platform.setup.passkey.${text}`)}</StepHeading>
      <p style={setupSmallTextStyle}>{t(`platform.setup.passkey.${text}.hint`)}</p>
      <StepError model={model} />
      {made > 0 ? (
        <div>
          <p id="passkeys-made" style={setupSmallTextStyle}>{t('platform.setup.passkey.made')}</p>
          <ul aria-labelledby="passkeys-made" style={{ margin: 0, paddingLeft: tokens.space.lg }}>
            {model.passkeys.map((passkey, index) => (
              <li key={index} style={{ overflowWrap: 'anywhere' }}>{passkey}</li>
            ))}
          </ul>
        </div>
      ) : null}
      {enough ? <div>{goOn}</div> : (
        <NewPasskeyForm submitting={model.submitting} submitLabel={t(`platform.setup.passkey.${text}.submit`)}
          onAdd={model.addPasskey}>
          {goOn}
        </NewPasskeyForm>
      )}
    </section>
  );
}

function CodesStep({ model }: { readonly model: PlatformSetupViewModel }) {
  const { Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <NewRecoveryCodes codes={model.codes} submitting={model.submitting} submitLabel={t('platform.setup.codes.submit')}
      onStored={model.complete}
      before={(
        <>
          {model.codesReplaced ? <Alert severity="warning">{t('platform.setup.codes.replaced')}</Alert> : null}
          <StepError model={model} />
        </>
      )} />
  );
}

function DoneStep({ model, signIn }: { readonly model: PlatformSetupViewModel; readonly signIn: () => void }) {
  const { Button, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <StepHeading>{t('platform.setup.done.title')}</StepHeading>
      <p style={setupSmallTextStyle}>{t('platform.setup.done.body')}</p>
      {model.otherCodes
        ? <Alert severity="warning">{t('platform.setup.done.otherCodes')}</Alert>
        : <p style={setupSmallTextStyle}>{t('platform.setup.done.codes')}</p>}
      {model.firstSetup ? null : <p style={setupSmallTextStyle}>{t('platform.setup.done.again')}</p>}
      <div><Button onClick={signIn}>{t('platform.setup.signIn')}</Button></div>
    </section>
  );
}

/** The setup did not begin, or cannot go on here; it may be complete all the same, unless another tab goes on. */
function Ended({ model, signIn }: { readonly model: PlatformSetupViewModel; readonly signIn: () => void }) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const { view, error } = model;
  return (
    <SetupNotice title={t(`platform.setup.${view}.title`)}>
      <p style={{ margin: `0 0 ${tokens.space.md}` }}>
        {view === 'not_opened'
          ? t(`platform.setup.not_opened.${error}`, errorText(t, error))
          : t(`platform.setup.${view}.body`)}
      </p>
      {view === 'not_opened' ? (
        <Button loading={model.submitting} onClick={() => void model.open()}>{t('platform.setup.retry')}</Button>
      ) : null}
      {view === 'setup_invalid' || view === 'setup_void' || view === 'setup_expired'
        ? <Button onClick={signIn}>{t('platform.setup.signIn')}</Button> : null}
    </SetupNotice>
  );
}

function StepError({ model }: { readonly model: PlatformSetupViewModel }) {
  const { Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return model.error ? <Alert severity="error">{errorText(t, model.error)}</Alert> : null;
}

/** What the setup says of its own, or what the login says about the same thing. */
function errorText(t: (key: string, otherwise?: string) => string, error: string | null): string {
  return t(`platform.setup.error.${error}`, t(`platform.error.${error}`, t('platform.setup.error.unavailable')));
}
