/**
 * @file Recovery code field
 * @description Where a person types a recovery code. It is a secret that is typed from paper, so it is shown;
 * but no password manager offers another one.
 */

import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';

/** A code has 25 characters; people type spaces and dashes with it. */
const MAX_LENGTH = 128;

/** For the form around the field, which takes this from it: no spell checker gets the code, no keyboard corrects it. */
export const recoveryCodeForm = { spellCheck: false, autoCapitalize: 'characters', autoCorrect: 'off' } as const;

export function RecoveryCodeInput({ value, disabled, helperText, autoFocus = false, onChange }: {
  readonly value: string;
  readonly disabled: boolean;
  readonly helperText: string;
  readonly autoFocus?: boolean;
  readonly onChange: (code: string) => void;
}) {
  const { Input } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  return (
    <Input type="text" name="recovery-code" autoComplete="off" label={t('platform.recovery.code')} value={value}
      helperText={helperText} autoFocus={autoFocus} fullWidth required size="large" maxLength={MAX_LENGTH}
      disabled={disabled} onChange={(event) => onChange(event.target.value)} />
  );
}
