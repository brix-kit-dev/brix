/**
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import { createContext, useContext } from 'react';
import type { ComponentSize, FormProps } from '@brix-sdk/runtime-sdk-api-web';

// MUI draws fields in two sizes; the theme (theme/MuiThemeProvider.tsx) draws the third.
declare module '@mui/material/TextField' {
  interface TextFieldPropsSizeOverrides {
    large: true;
  }
}
declare module '@mui/material/Autocomplete' {
  interface AutocompletePropsSizeOverrides {
    large: true;
  }
}

/** What a form says for all of its fields. */
export type FormDefaults = Required<Pick<FormProps, 'layout' | 'labelAlign' | 'disabled' | 'requiredMark' | 'colon'>>
  & Pick<FormProps, 'labelWidth' | 'size'>;

export const FormContext = createContext<FormDefaults>({
  layout: 'vertical',
  labelAlign: 'right',
  disabled: false,
  requiredMark: true,
  colon: false,
});

/** What an item of a form says for the field inside: who names it, who describes it, and what is wrong. */
export interface FormItemDefaults {
  readonly labelId?: string;
  readonly helpId?: string;
  readonly required?: boolean;
  readonly error?: boolean;
}

export const FormItemContext = createContext<FormItemDefaults>({});

/** A control is disabled when its form is, and has the size of its form unless the page gives it one. */
export function useControl(disabled: boolean | undefined, size: ComponentSize | undefined) {
  const form = useContext(FormContext);
  const own = size ?? form.size ?? 'medium';
  return {
    disabled: Boolean(disabled) || form.disabled,
    size: own,
    /** MUI draws boxes to tick and switches in two sizes. */
    boxSize: own === 'small' ? 'small' : 'medium',
  } as const;
}

/** The ARIA attributes of a field: its own helper text and the item of the form around it both describe it. */
export function useFieldAria(named: boolean, ownHelpId?: string) {
  const item = useContext(FormItemContext);
  const describedBy = [ownHelpId, item.helpId].filter(Boolean).join(' ');
  return {
    ...(!named && item.labelId && { 'aria-labelledby': item.labelId }),
    ...(describedBy && { 'aria-describedby': describedBy }),
    ...(item.required && { 'aria-required': true }),
  };
}
