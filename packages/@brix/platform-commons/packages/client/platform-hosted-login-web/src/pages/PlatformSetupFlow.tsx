/**
 * @file Setup of the platform's administrators
 * @description An administrator with a setup link registers one passkey or two and stores the recovery
 * codes, for the first time or again (identity-auth BRX-IA-ONBOARD-001, BRX-IA-RECOVERY-001). Whoever asked
 * for the link with a recovery code gives that code again first. Nothing is set up before the last button,
 * and then everything at once.
 */

import { useEffect, useRef, useState, type CSSProperties, type FormEvent, type ReactNode } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { usePlatformSetup, type PlatformSetupViewModel } from '../hooks/usePlatformSetup';
import { deviceName, type CreatePasskey } from '../passkey';
import type { PlatformSetupRepository } from '../repositories/PlatformSetupRepository';
import { hostedLoginTokens as tokens } from '../theme';
import { RecoveryCodeInput, recoveryCodeForm } from './RecoveryCodeInput';
import {
  SetupAccount,
  SetupNotice,
  SetupPage,
  SetupSteps,
  setupHeadingStyle,
  setupPanelStyle,
  setupSmallTextStyle,
} from './SetupLayout';

const MAX_PASSKEYS = 2;
const MAX_NAME_LENGTH = 64;

const panelStyle: CSSProperties = { ...setupPanelStyle, display: 'grid', gap: tokens.space.md };
const buttonsStyle: CSSProperties = { display: 'flex', flexWrap: 'wrap', gap: tokens.space.md };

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
  const { Input, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [name, setName] = useState('');
  const made = model.passkeys.length;
  const text = made === 0 ? 'first' : made < MAX_PASSKEYS ? 'second' : 'enough';

  const add = () => model.addPasskey((passkey) => name.trim() || (passkey.elsewhere
    ? t('platform.setup.passkey.elsewhere')
    : deviceName(navigator.userAgent) ?? t('platform.setup.passkey.thisDevice')));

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
      {made < MAX_PASSKEYS ? (
        <Input
          type="text"
          name="passkey-name"
          autoComplete="off"
          label={t('platform.setup.passkey.name')}
          helperText={t('platform.setup.passkey.name.help')}
          value={name}
          maxLength={MAX_NAME_LENGTH}
          disabled={model.submitting}
          onChange={(event) => setName(event.target.value)}
        />
      ) : null}
      <div style={buttonsStyle}>
        {made < MAX_PASSKEYS ? (
          <Button loading={model.submitting} onClick={() => void add()}>
            {t(`platform.setup.passkey.${text}.submit`)}
          </Button>
        ) : null}
        {made > 0 ? (
          <Button variant={made < MAX_PASSKEYS ? 'secondary' : 'primary'} disabled={model.submitting}
            onClick={() => void model.showCodes()}>
            {t(made < MAX_PASSKEYS ? 'platform.setup.passkey.skip' : 'platform.setup.passkey.next')}
          </Button>
        ) : null}
      </div>
    </section>
  );
}

function CodesStep({ model }: { readonly model: PlatformSetupViewModel }) {
  const { Button, Checkbox, Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [stored, setStored] = useState(false);
  const [copied, setCopied] = useState<'copied' | 'not_copied' | null>(null);
  const copy = () => navigator.clipboard.writeText(model.codes.join('\n'))
    .then(() => setCopied('copied'), () => setCopied('not_copied'));

  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <StepHeading>{t('platform.setup.codes.title')}</StepHeading>
      <p style={setupSmallTextStyle}>{t('platform.setup.codes.hint')}</p>
      {model.codesReplaced ? <Alert severity="warning">{t('platform.setup.codes.replaced')}</Alert> : null}
      <StepError model={model} />
      <ol
        aria-label={t('platform.setup.step.codes')}
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(min(100%, 320px), 1fr))',
          gap: tokens.space.sm,
          margin: 0,
          padding: `${tokens.space.md} ${tokens.space.md} ${tokens.space.md} ${tokens.space.xl}`,
          borderRadius: tokens.shape.sm,
          border: `1px solid ${tokens.colors.border.subtle}`,
          background: tokens.colors.surface.page,
        }}
      >
        {model.codes.map((code) => <li key={code}><code style={{ overflowWrap: 'anywhere' }}>{code}</code></li>)}
      </ol>
      <div style={{ ...buttonsStyle, alignItems: 'center' }}>
        <Button variant="secondary" onClick={() => void copy()}>{t('platform.setup.codes.copy')}</Button>
        <span role="status" style={setupSmallTextStyle}>{copied ? t(`platform.setup.codes.${copied}`) : ''}</span>
      </div>
      <Checkbox checked={stored} disabled={model.submitting} onChange={(event) => setStored(event.target.checked)}>
        {t('platform.setup.codes.stored')}
      </Checkbox>
      <div>
        <Button loading={model.submitting} disabled={!stored} onClick={() => void model.complete()}>
          {t('platform.setup.codes.submit')}
        </Button>
      </div>
    </section>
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

/** The button that led here is gone, so the keyboard and a screen reader go on from the new step's heading. */
export function StepHeading({ children }: { readonly children: ReactNode }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => heading.current?.focus(), []);
  return <h2 ref={heading} tabIndex={-1} style={{ ...setupHeadingStyle, outline: 'none' }}>{children}</h2>;
}
