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
import { useId, type FC, type KeyboardEvent } from 'react';
import Box from '@mui/material/Box';
import Divider from '@mui/material/Divider';
import Drawer from '@mui/material/Drawer';
import IconButton from '@mui/material/IconButton';
import Typography from '@mui/material/Typography';
import CloseIcon from '@mui/icons-material/Close';
import type { DrawerProps } from '@brix-sdk/runtime-sdk-api-web';
import { testIdOf } from './MuiModal';

const WIDTH = { default: 378, large: 736 };
const HEIGHT = { default: 256, large: 400 };

/** Without its mask it is a panel beside the page, which goes on working; with it, it is a dialog. */
export const MuiDrawer: FC<DrawerProps> = ({
  open,
  title,
  placement = 'right',
  size = 'default',
  width,
  height,
  closable = true,
  maskClosable = true,
  mask = true,
  keyboard = true,
  zIndex,
  extra,
  footer,
  onClose,
  afterOpenChange,
  className,
  style,
  headerStyle,
  bodyStyle,
  'data-testid': testId,
  children,
}) => {
  const titleId = useId();
  const extent = placement === 'left' || placement === 'right'
    ? { width: width ?? WIDTH[size] }
    : { height: height ?? HEIGHT[size] };

  return (
    <Drawer
      open={open}
      anchor={placement}
      variant={mask ? 'temporary' : 'persistent'}
      onClose={(_event, reason) => {
        if (reason === 'backdropClick' ? maskClosable : keyboard) {
          onClose();
        }
      }}
      {...(mask ? undefined : {
        onKeyDown: (event: KeyboardEvent) => {
          if (event.key === 'Escape' && keyboard) {
            onClose();
          }
        },
      })}
      sx={{ zIndex }}
      slotProps={{
        transition: { onEntered: () => afterOpenChange?.(true), onExited: () => afterOpenChange?.(false) },
        paper: {
          ...testIdOf(testId),
          role: 'dialog',
          'aria-labelledby': title ? titleId : undefined,
          className,
          style: { ...extent, ...style },
          sx: { zIndex, maxWidth: '100%', maxHeight: '100%' },
        },
      }}
    >
      {(title || closable || extra) && (
        <>
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, p: 2, minHeight: 56 }} style={headerStyle}>
            <Typography id={titleId} variant="h6" component="h2" sx={{ flex: 1, minWidth: 0, overflowWrap: 'anywhere' }}>
              {title}
            </Typography>
            {extra}
            {closable && (
              <IconButton aria-label="Close" edge="end" onClick={() => onClose()}>
                <CloseIcon />
              </IconButton>
            )}
          </Box>
          <Divider />
        </>
      )}
      <Box sx={{ flex: 1, overflow: 'auto', p: 2, position: 'relative' }} style={bodyStyle}>{children}</Box>
      {footer && (
        <>
          <Divider />
          <Box sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'flex-end', gap: 1, p: 2 }}>
            {footer}
          </Box>
        </>
      )}
    </Drawer>
  );
};

export default MuiDrawer;
