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
import type { PopoverPlacement } from '@brix-sdk/runtime-sdk-api-web';

/** The contract's placements by the names that MUI's Tooltip knows; those of a Popconfirm are some of them. */
export const PLACEMENTS = {
  top: 'top',
  topLeft: 'top-start',
  topRight: 'top-end',
  bottom: 'bottom',
  bottomLeft: 'bottom-start',
  bottomRight: 'bottom-end',
  left: 'left',
  leftTop: 'left-start',
  leftBottom: 'left-end',
  right: 'right',
  rightTop: 'right-start',
  rightBottom: 'right-end',
} as const satisfies Record<PopoverPlacement, string>;

const OPPOSITE = { top: 'bottom', bottom: 'top', left: 'right', right: 'left' } as const;
const ACROSS = { start: 'left', center: 'center', end: 'right' } as const;
const DOWN = { start: 'top', center: 'center', end: 'bottom' } as const;

/** The same placement as the two points that MUI's Popover lays on each other. */
export function origins(placement: PopoverPlacement) {
  const [side, align = 'center'] = PLACEMENTS[placement].split('-') as [keyof typeof OPPOSITE, keyof typeof ACROSS | undefined];
  if (side === 'top' || side === 'bottom') {
    return {
      anchorOrigin: { vertical: side, horizontal: ACROSS[align] },
      transformOrigin: { vertical: OPPOSITE[side] as 'top' | 'bottom', horizontal: ACROSS[align] },
    };
  }
  return {
    anchorOrigin: { vertical: DOWN[align], horizontal: side },
    transformOrigin: { vertical: DOWN[align], horizontal: OPPOSITE[side] as 'left' | 'right' },
  };
}
