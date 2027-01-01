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
import type { FC, MouseEvent } from 'react';
import ButtonBase from '@mui/material/ButtonBase';
import Chip from '@mui/material/Chip';
import CancelIcon from '@mui/icons-material/Cancel';
import type { TagProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';

/** A tag may stand in a row that can be pressed itself. */
const only = (action: (() => void) | undefined) => (event: MouseEvent) => {
  event.stopPropagation();
  action?.();
};

/** What is pressed and what closes the tag are two buttons beside each other: HTML allows none inside another. */
export const MuiTag: FC<TagProps> = ({
  color = 'default',
  variant = 'filled',
  size = 'medium',
  closable = false,
  clickable = false,
  icon,
  disabled = false,
  onClose,
  onClick,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const face = <>{icon && <MuiIcon name={icon} size={16} />}{children}</>;
  return (
    <Chip
      color={color}
      variant={variant}
      size={size === 'small' ? 'small' : 'medium'}
      disabled={disabled}
      style={style}
      className={className}
      data-testid={testId}
      slotProps={{ label: { sx: { display: 'flex', alignItems: 'center', alignSelf: 'stretch', gap: 0.5, pr: closable ? 0.5 : undefined } } }}
      label={(
        <>
          {clickable
            ? <ButtonBase disabled={disabled} onClick={only(onClick)} sx={{ alignSelf: 'stretch', gap: 0.5, ml: -1.5, pl: 1.5, mr: closable ? 0 : -1.5, pr: closable ? 0 : 1.5, font: 'inherit' }}>{face}</ButtonBase>
            : face}
          {closable && (
            <ButtonBase aria-label="Close" disabled={disabled} onClick={only(onClose)} sx={{ width: 24, height: 24, borderRadius: '50%', opacity: 0.6, '&:hover': { opacity: 1 } }}>
              <CancelIcon sx={{ fontSize: size === 'small' ? 16 : 20 }} />
            </ButtonBase>
          )}
        </>
      )}
    />
  );
};

export default MuiTag;
