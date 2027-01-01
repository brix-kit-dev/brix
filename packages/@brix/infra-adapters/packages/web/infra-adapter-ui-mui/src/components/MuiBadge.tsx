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
import Badge from '@mui/material/Badge';
import type { BadgeProps } from '@brix-sdk/runtime-sdk-api-web';

/** A screen reader hears the count, which MUI would hide. */
export const MuiBadge: FC<BadgeProps> = ({ count, showZero = false, dot = false, offset, invisible = false, ...props }) => {
  const shown = !invisible && (dot || (count !== undefined && (count !== 0 || showZero)));
  return (
    <Badge
      {...props}
      badgeContent={dot ? undefined : count}
      showZero={showZero}
      variant={dot ? 'dot' : 'standard'}
      color={props.color ?? 'primary'}
      invisible={invisible}
      slotProps={{ badge: { 'aria-hidden': shown ? undefined : true, style: offset && { right: offset[0], top: offset[1] } } }}
    />
  );
};

export default MuiBadge;
