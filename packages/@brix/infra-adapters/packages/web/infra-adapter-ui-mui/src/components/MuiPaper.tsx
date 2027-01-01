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
import Paper from '@mui/material/Paper';
import type { PaperElevation, PaperProps } from '@brix-sdk/runtime-sdk-api-web';

const ELEVATION: Record<PaperElevation, number> = { 0: 0, 1: 1, 2: 3, 3: 8, 4: 16 };

export const MuiPaper: FC<PaperProps> = ({ elevation = 1, variant = 'elevation', component = 'div', ...props }) => (
  <Paper {...props} component={component} variant={variant} elevation={variant === 'elevation' ? ELEVATION[elevation] : 0} />
);

export default MuiPaper;
