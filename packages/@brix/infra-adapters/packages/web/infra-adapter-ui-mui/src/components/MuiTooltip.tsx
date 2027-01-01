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
import Tooltip from '@mui/material/Tooltip';
import type { TooltipProps } from '@brix-sdk/runtime-sdk-api-web';
import { OverlayTarget } from '../internal/OverlayTarget';

/** Shows at the mouse, at the focus of the keyboard, and at a long press of a finger. */
export const MuiTooltip: FC<TooltipProps> = ({
  title,
  placement = 'top',
  arrow = true,
  enterDelay = 100,
  leaveDelay = 0,
  disabled = false,
  style,
  className,
  children,
}) => (
  <Tooltip
    describeChild
    title={disabled ? '' : title}
    placement={placement}
    arrow={arrow}
    enterDelay={enterDelay}
    leaveDelay={leaveDelay}
    slotProps={{ tooltip: { className, style } }}
  >
    <OverlayTarget>{children}</OverlayTarget>
  </Tooltip>
);

export default MuiTooltip;
