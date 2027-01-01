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
import Divider from '@mui/material/Divider';
import Stack from '@mui/material/Stack';
import type { StackProps } from '@brix-sdk/runtime-sdk-api-web';

export const MuiStack: FC<StackProps> = ({
  direction = 'column',
  spacing = 0,
  align,
  justify,
  wrap,
  divider = false,
  fullWidth = false,
  component = 'div',
  style,
  className,
  'data-testid': testId,
  children,
}) => (
  <Stack
    component={component}
    direction={direction}
    // In pixels, and as the CSS gap: a page may set one of its own in `style`.
    useFlexGap
    spacing={`${spacing}px`}
    divider={divider ? <Divider orientation={direction.startsWith('column') ? 'horizontal' : 'vertical'} flexItem /> : undefined}
    sx={{ alignItems: align, justifyContent: justify, flexWrap: wrap, width: fullWidth ? '100%' : undefined }}
    style={style}
    className={className}
    data-testid={testId}
  >
    {children}
  </Stack>
);

export default MuiStack;
