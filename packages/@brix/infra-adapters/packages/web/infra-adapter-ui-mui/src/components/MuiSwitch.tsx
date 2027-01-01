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
import Box from '@mui/material/Box';
import CircularProgress from '@mui/material/CircularProgress';
import Switch from '@mui/material/Switch';
import type { SwitchProps } from '@brix-sdk/runtime-sdk-api-web';
import { useControl, useFieldAria } from '../internal/form';

declare module '@mui/material/Switch' {
  interface SwitchInputSlotPropsOverrides {
    'data-testid'?: string;
  }
}

/** MUI's switch has no room for a text inside: `checkedChildren` and `unCheckedChildren` are not drawn. */
export const MuiSwitch: FC<SwitchProps> = ({
  disabled,
  loading = false,
  size,
  checkedChildren: _on,
  unCheckedChildren: _off,
  style,
  className,
  'data-testid': testId,
  ...props
}) => {
  const control = useControl(disabled || loading, size);
  const aria = useFieldAria(false);

  return (
    <Box sx={{ position: 'relative', display: 'inline-flex', alignItems: 'center' }} style={style} className={className}>
      <Switch
        {...props}
        disabled={control.disabled}
        size={control.fieldSize}
        slotProps={{ input: { ...aria, 'aria-busy': loading, 'data-testid': testId } }}
      />
      {loading && (
        <CircularProgress size={16} aria-hidden sx={{ position: 'absolute', top: 'calc(50% - 8px)', left: 'calc(50% - 8px)' }} />
      )}
    </Box>
  );
};

export default MuiSwitch;
