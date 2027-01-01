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
import Avatar from '@mui/material/Avatar';
import type { AvatarProps, AvatarShape, ComponentSize } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';

const SIZE: Record<ComponentSize, number> = { small: 24, medium: 40, large: 56 };
const RADIUS: Record<AvatarShape, string | number> = { circle: '50%', square: 0, rounded: 8 };

export const MuiAvatar: FC<AvatarProps> = ({
  size = 'medium',
  shape = 'circle',
  fallback,
  icon,
  backgroundColor,
  style,
  children,
  ...props
}) => {
  const extent = typeof size === 'number' ? size : SIZE[size];
  return (
    <Avatar {...props} style={{ width: extent, height: extent, fontSize: extent / 2, borderRadius: RADIUS[shape], backgroundColor, ...style }}>
      {children ?? fallback ?? (icon && <MuiIcon name={icon} size={extent * 0.6} color="inherit" />)}
    </Avatar>
  );
};

export default MuiAvatar;
