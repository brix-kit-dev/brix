/**
 * @file Passkeys and recovery codes on the platform pages
 * @description What the setup and the account page of the platform's administrators have in common: a panel, the
 * name and the button for a new passkey, and new recovery codes that a person has to store.
 */

import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { deviceName, type NameOf } from '../passkey';
import { hostedLoginTokens as tokens } from '../theme';
import { setupHeadingStyle, setupPanelStyle, setupSmallTextStyle } from './SetupLayout';

const MAX_NAME_LENGTH = 64;

export const panelStyle: CSSProperties = { ...setupPanelStyle, display: 'grid', gap: tokens.space.md };
export const buttonsStyle: CSSProperties = { display: 'flex', flexWrap: 'wrap', gap: tokens.space.md };

/** The button that led here is gone, so the keyboard and a screen reader go on from the new step's heading. */
export function StepHeading({ children }: { readonly children: ReactNode }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => heading.current?.focus(), []);
  return <h2 ref={heading} tabIndex={-1} style={{ ...setupHeadingStyle, outline: 'none' }}>{children}</h2>;
}

/** Makes a passkey under the name that the person types, or else the name of the thing that it is on. */
export function NewPasskeyForm({ submitting, submitLabel, onAdd, children }: {
  readonly submitting: boolean;
  readonly submitLabel: string;
  readonly onAdd: (nameOf: NameOf) => Promise<void>;
  /** What else there is to press. */
  readonly children?: ReactNode;
}) {
  const { Input, Button } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [name, setName] = useState('');
  const nameOf: NameOf = (passkey) => name.trim() || (passkey.elsewhere
    ? t('platform.setup.passkey.elsewhere')
    : deviceName(navigator.userAgent) ?? t('platform.setup.passkey.thisDevice'));
  return (
    <>
      <Input
        type="text"
        name="passkey-name"
        autoComplete="off"
        label={t('platform.setup.passkey.name')}
        helperText={t('platform.setup.passkey.name.help')}
        value={name}
        maxLength={MAX_NAME_LENGTH}
        disabled={submitting}
        onChange={(event) => setName(event.target.value)}
      />
      <div style={buttonsStyle}>
        <Button loading={submitting} onClick={() => void onAdd(nameOf)}>{submitLabel}</Button>
        {children}
      </div>
    </>
  );
}

/** New recovery codes, which are shown only now; they count once the person says that they are stored. */
export function NewRecoveryCodes({ codes, submitting, submitLabel, onStored, before, children }: {
  readonly codes: readonly string[];
  readonly submitting: boolean;
  readonly submitLabel: string;
  readonly onStored: () => Promise<void>;
  /** What to say above the codes. */
  readonly before: ReactNode;
  /** What else there is to press. */
  readonly children?: ReactNode;
}) {
  const { Button, Checkbox } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  const [stored, setStored] = useState(false);
  const [copied, setCopied] = useState<'copied' | 'not_copied' | null>(null);
  const copy = () => navigator.clipboard.writeText(codes.join('\n'))
    .then(() => setCopied('copied'), () => setCopied('not_copied'));

  return (
    <section className="hosted-setup-panel" style={panelStyle}>
      <StepHeading>{t('platform.setup.codes.title')}</StepHeading>
      <p style={setupSmallTextStyle}>{t('platform.setup.codes.hint')}</p>
      {before}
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
        {codes.map((code) => <li key={code}><code style={{ overflowWrap: 'anywhere' }}>{code}</code></li>)}
      </ol>
      <div style={{ ...buttonsStyle, alignItems: 'center' }}>
        <Button variant="secondary" onClick={() => void copy()}>{t('platform.setup.codes.copy')}</Button>
        <span role="status" style={setupSmallTextStyle}>{copied ? t(`platform.setup.codes.${copied}`) : ''}</span>
      </div>
      <Checkbox checked={stored} disabled={submitting} onChange={(event) => setStored(event.target.checked)}>
        {t('platform.setup.codes.stored')}
      </Checkbox>
      <div style={buttonsStyle}>
        <Button loading={submitting} disabled={!stored} onClick={() => void onStored()}>{submitLabel}</Button>
        {children}
      </div>
    </section>
  );
}
