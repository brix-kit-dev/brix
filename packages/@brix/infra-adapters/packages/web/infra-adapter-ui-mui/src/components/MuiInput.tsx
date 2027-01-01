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
import { useContext, useId, type FC } from 'react';
import InputAdornment from '@mui/material/InputAdornment';
import TextField from '@mui/material/TextField';
import type { InputProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';
import { FormItemContext, useControl, useFieldAria } from '../internal/form';

export const MuiInput: FC<InputProps> = ({
  type = 'text',
  label,
  helperText,
  error,
  disabled,
  readOnly,
  size,
  startAdornment,
  endAdornment,
  maxLength,
  multiline = false,
  rows = 3,
  'data-testid': testId,
  ...props
}) => {
  const id = useId();
  const item = useContext(FormItemContext);
  const control = useControl(disabled, size);
  const aria = useFieldAria(Boolean(label), helperText ? `${id}-helper-text` : undefined);

  return (
    <TextField
      {...props}
      id={id}
      type={multiline ? undefined : type}
      label={label}
      helperText={helperText}
      error={error ?? item.error}
      disabled={control.disabled}
      size={control.fieldSize}
      multiline={multiline}
      rows={multiline ? rows : undefined}
      slotProps={{
        input: {
          startAdornment: startAdornment && (
            <InputAdornment position="start"><MuiIcon name={startAdornment} size="small" color="inherit" /></InputAdornment>
          ),
          endAdornment: endAdornment && (
            <InputAdornment position="end"><MuiIcon name={endAdornment} size="small" color="inherit" /></InputAdornment>
          ),
        },
        htmlInput: { ...aria, maxLength, readOnly, 'data-testid': testId },
      }}
    />
  );
};

export default MuiInput;
