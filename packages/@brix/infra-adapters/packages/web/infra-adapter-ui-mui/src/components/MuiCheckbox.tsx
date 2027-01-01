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
import type { FC } from 'react';
import Checkbox from '@mui/material/Checkbox';
import FormControlLabel from '@mui/material/FormControlLabel';
import type { CheckboxProps } from '@brix-sdk/runtime-sdk-api-web';
import { useControl, useFieldAria } from '../internal/form';

declare module '@mui/material/Checkbox' {
  interface CheckboxInputSlotPropsOverrides {
    'data-testid'?: string;
  }
}

export const MuiCheckbox: FC<CheckboxProps> = ({
  disabled,
  size,
  style,
  className,
  'data-testid': testId,
  children,
  ...props
}) => {
  const control = useControl(disabled, size);
  const aria = useFieldAria(Boolean(children));
  const around = { style, className };
  const box = (
    <Checkbox
      {...props}
      {...(children ? undefined : around)}
      disabled={control.disabled}
      size={control.fieldSize}
      slotProps={{ input: { ...aria, 'data-testid': testId } }}
    />
  );
  return children ? <FormControlLabel {...around} control={box} label={children} /> : box;
};

export default MuiCheckbox;
