/**
 * @file Account page of the platform's administrators
 * @description Where administrators look after their own passkeys and recovery codes (identity-auth
 * BRX-IA-CRED-002, BRX-IA-CRED-004). It asks for the passkey first, unless they have just signed in.
 */

import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import {
  usePlatformAccount,
  type PlatformAccountServices,
  type PlatformAccountViewModel,
} from '../hooks/usePlatformAccount';
import type { PlatformPasskey } from '../repositories/PlatformAccountRepository';
import { hostedLoginTokens as tokens } from '../theme';
import { NewPasskeyForm, NewRecoveryCodes, StepHeading, buttonsStyle, panelStyle } from './PlatformCredentials';
import { SetupAccount, SetupNotice, SetupPage, setupHeadingStyle, setupSmallTextStyle } from './SetupLayout';

export function PlatformAccountPage({ services, goOn }: {
  readonly services: PlatformAccountServices;
  /** Leaves for the console, on the way that the server names. */
  readonly goOn: (continueUrl?: string) => void;
}) {
  const model = usePlatformAccount(services);
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <SetupPage title={t('platform.account.title')} subtitle={t('platform.account.subtitle')}>
      <div style={{ display: 'grid', gap: tokens.space.lg }}>
        <Content model={model} goOn={goOn} />
      </div>
    </SetupPage>
  );
}

function Content({ model, goOn }: {
  readonly model: PlatformAccountViewModel;
  readonly goOn: (continueUrl?: string) => void;
}) {
  const { Button, Spin } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [leaving, setLeaving] = useState(false);
  switch (model.view) {
    case 'loading':
      return <div style={{ minHeight: 220, display: 'grid', placeItems: 'center' }}><Spin /></div>;
    case 'unavailable':
      return (
        <>
          <Said model={model} />
          <SetupNotice title={t('platform.account.unavailable.title')}>
            <p style={{ margin: `0 0 ${tokens.space.md}` }}>{errorText(t, model.error)}</p>
            <Button loading={model.submitting} onClick={() => void model.load()}>{t('platform.setup.retry')}</Button>
          </SetupNotice>
        </>
      );
    case 'verify':
      return <Verify model={model} />;
    case 'codes':
      return <Codes key={model.codes[0]} model={model} />;
    default:
      return (
        <>
          <SetupAccount email={model.account.email ?? ''} />
          <Said model={model} />
          <Passkeys model={model} />
          <CodesLeft model={model} />
          <div>
            <Button disabled={model.submitting || leaving} onClick={() => {
              setLeaving(true);
              goOn(model.account.continueUrl);
            }}>
              {t('platform.account.goOn')}
            </Button>
          </div>
        </>
      );
  }
}

/** What the last step has done, or why it has not. The button that was pressed may be gone, so the focus is here. */
function Said({ model }: { readonly model: PlatformAccountViewModel }) {
  const { Alert } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const { changed, missed, view } = model;
  const error = view === 'unavailable' ? null : model.error;
  const said = useRef<HTMLDivElement>(null);
  useEffect(() => said.current?.focus(), [error, changed, missed]);
  return error || changed || missed ? (
    <div ref={said} tabIndex={-1} style={{ display: 'grid', gap: tokens.space.md, outline: 'none' }}>
      {changed ? <Alert severity="success">{t(`platform.account.changed.${changed}`)}</Alert> : null}
      {error || missed ? (
        <Alert severity="error">
          {error ? <div>{view === 'verify' ? loginErrorText(t, error) : errorText(t, error)}</div> : null}
          {missed ? <div>{t(`platform.account.missed.${missed}`)}</div> : null}
        </Alert>
      ) : null}
    </div>
  ) : null;
}

function Verify({ model }: { readonly model: PlatformAccountViewModel }) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <StepHeading>{t('platform.account.verify.title')}</StepHeading>
      <p style={setupSmallTextStyle}>{t('platform.account.verify.body')}</p>
      <Said model={model} />
      <div>
        <Button loading={model.submitting} onClick={() => void model.verify()}>
          {t('platform.account.verify.submit')}
        </Button>
      </div>
    </section>
  );
}

function Passkeys({ model }: { readonly model: PlatformAccountViewModel }) {
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [removing, setRemoving] = useState<string | null>(null);
  const passkeys = model.account.passkeys ?? [];
  const only = passkeys.length === 1;
  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <h2 id="passkeys" style={setupHeadingStyle}>{t('platform.account.passkeys')}</h2>
      <p style={setupSmallTextStyle}>{t(only ? 'platform.account.passkeys.only' : 'platform.account.passkeys.hint')}</p>
      <ul aria-labelledby="passkeys" style={{ display: 'grid', margin: 0, padding: 0, listStyle: 'none' }}>
        {passkeys.map((passkey) => (
          <li key={passkey.id} style={{ padding: `${tokens.space.md} 0`, borderTop: rule }}>
            <Passkey passkey={passkey}>
              {only || removing === passkey.id ? null : (
                <RemoveButton label={passkey.label} disabled={model.submitting}
                  onClick={() => setRemoving(passkey.id)} />
              )}
            </Passkey>
            {removing === passkey.id ? (
              <Removal current={passkey.current} submitting={model.submitting}
                confirm={() => model.removePasskey(passkey.id).then(() => setRemoving(null))}
                cancel={() => setRemoving(null)} />
            ) : null}
          </li>
        ))}
      </ul>
      <NewPasskeyForm key={passkeys.length} submitting={model.submitting}
        submitLabel={t('platform.setup.passkey.second.submit')} onAdd={model.addPasskey} />
    </section>
  );
}

const rule = `1px solid ${tokens.colors.border.subtle}`;

function textOf(time: string, locale: string): string {
  return new Date(time).toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'short' });
}

function Passkey({ passkey, children }: { readonly passkey: PlatformPasskey; readonly children: ReactNode }) {
  const { t, locale } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const { label, registeredAt, lastUsedAt, synced, current } = passkey;
  const facts = [
    `${t('platform.account.passkey.registered')} ${textOf(registeredAt, locale)}`,
    lastUsedAt ? `${t('platform.account.passkey.lastUsed')} ${textOf(lastUsedAt, locale)}`
      : t('platform.account.passkey.unused'),
    t(synced ? 'platform.account.passkey.synced' : 'platform.account.passkey.oneDevice'),
    ...(current ? [t('platform.account.passkey.current')] : []),
  ];
  return (
    <div style={{ ...buttonsStyle, justifyContent: 'space-between', alignItems: 'center' }}>
      <div style={{ minWidth: 0, flex: '1 1 260px' }}>
        <strong style={{ overflowWrap: 'anywhere' }}>{label}</strong>
        <p style={setupSmallTextStyle}>{facts.join(' · ')}</p>
      </div>
      {children}
    </div>
  );
}

function RemoveButton({ label, disabled, onClick }: {
  readonly label: string;
  readonly disabled: boolean;
  readonly onClick: () => void;
}) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Button variant="secondary" disabled={disabled} onClick={onClick}>
      {t('platform.account.passkey.remove')}<span className="hosted-only-read"> {label}</span>
    </Button>
  );
}

/** Asks once more: what is removed here, only its owner can register again. */
function Removal({ current, submitting, confirm, cancel }: {
  readonly current: boolean;
  readonly submitting: boolean;
  readonly confirm: () => Promise<void>;
  readonly cancel: () => void;
}) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const question = useRef<HTMLParagraphElement>(null);
  useEffect(() => question.current?.focus(), []);
  return (
    <div style={{ display: 'grid', gap: tokens.space.md, marginTop: tokens.space.md }}>
      <p ref={question} tabIndex={-1} style={{ ...setupSmallTextStyle, outline: 'none' }}>
        {t('platform.account.passkey.remove.body')}{current ? ` ${t('platform.account.passkey.remove.current')}` : ''}
      </p>
      <div style={buttonsStyle}>
        <Button variant="danger" loading={submitting} onClick={() => void confirm()}>
          {t('platform.account.passkey.remove.submit')}
        </Button>
        <Button variant="secondary" disabled={submitting} onClick={cancel}>{t('platform.account.cancel')}</Button>
      </div>
    </div>
  );
}

function CodesLeft({ model }: { readonly model: PlatformAccountViewModel }) {
  const { Button, Alert } = useUI();
  const { t, locale } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const { recoveryCodesLeft: left = 0, recoveryCodesMadeAt: madeAt = '' } = model.account;
  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <h2 style={setupHeadingStyle}>{t('platform.setup.step.codes')}</h2>
      <p style={setupSmallTextStyle}>{t('platform.account.codes.hint')}</p>
      {left > 0 ? <p style={{ margin: 0 }}>{t('platform.account.codes.left', { left, at: textOf(madeAt, locale) })}</p>
        : <Alert severity="warning">{t('platform.account.codes.none')}</Alert>}
      <div>
        <Button variant="secondary" loading={model.submitting} onClick={() => void model.showCodes()}>
          {t('platform.account.codes.new')}
        </Button>
      </div>
    </section>
  );
}

function Codes({ model }: { readonly model: PlatformAccountViewModel }) {
  const { Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <NewRecoveryCodes codes={model.codes} submitting={model.submitting}
      submitLabel={t('platform.account.codes.submit')} onStored={model.activateCodes}
      before={(
        <>
          <p style={setupSmallTextStyle}>{t('platform.account.codes.before')}</p>
          <Said model={model} />
        </>
      )}>
      <Button variant="secondary" disabled={model.submitting} onClick={() => void model.leaveCodes()}>
        {t('platform.account.cancel')}
      </Button>
    </NewRecoveryCodes>
  );
}

/** Where the person signs in, what the login page says comes first: "cancelled" is not about a new passkey there. */
function loginErrorText(t: (key: string, otherwise?: string) => string, error: string): string {
  return t(`platform.error.${error}`, errorText(t, error));
}

/** What this page says of its own, or what the setup and the login say about the same thing. */
function errorText(t: (key: string, otherwise?: string) => string, error: string | null): string {
  return t(`platform.account.error.${error}`,
    t(`platform.setup.error.${error}`, t(`platform.error.${error}`, t('platform.error.unavailable'))));
}
