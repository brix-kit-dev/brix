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
import { useId, useState, type FC } from 'react';
import Box from '@mui/material/Box';
import Popover from '@mui/material/Popover';
import Typography from '@mui/material/Typography';
import type { PopconfirmProps } from '@brix-sdk/runtime-sdk-api-web';
import { OverlayTarget } from '../internal/OverlayTarget';
import { origins } from '../internal/placement';
import { MuiButton } from './MuiButton';

export const MuiPopconfirm: FC<PopconfirmProps> = ({
  title,
  onConfirm,
  onCancel,
  okText = 'OK',
  cancelText = 'Cancel',
  disabled = false,
  placement = 'top',
  style,
  className,
  children,
}) => {
  const [open, setOpen] = useState(false);
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const titleId = useId();

  const answer = (tell: (() => void) | undefined) => (): void => {
    setOpen(false);
    tell?.();
  };

  return (
    <>
      <OverlayTarget ref={setAnchor} onClick={disabled ? undefined : () => setOpen(true)}>{children}</OverlayTarget>
      <Popover
        open={open}
        anchorEl={anchor}
        onClose={answer(onCancel)}
        {...origins(placement)}
        slotProps={{
          paper: {
            role: 'dialog',
            'aria-modal': true,
            'aria-labelledby': titleId,
            className,
            style,
            sx: { p: 2, minWidth: 200, maxWidth: 'min(350px, calc(100% - 32px))' },
          },
        }}
      >
        <Typography id={titleId} variant="body2" component="div" sx={{ mb: 1.5 }}>{title}</Typography>
        <Box sx={{ display: 'flex', flexWrap: 'wrap', justifyContent: 'flex-end', gap: 1 }}>
          <MuiButton size="small" variant="text" onClick={answer(onCancel)}>{cancelText}</MuiButton>
          <MuiButton size="small" onClick={answer(onConfirm)}>{okText}</MuiButton>
        </Box>
      </Popover>
    </>
  );
};

export default MuiPopconfirm;
