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
import type { FC, FocusEvent } from 'react';
import Box from '@mui/material/Box';
import Dialog from '@mui/material/Dialog';
import DialogActions from '@mui/material/DialogActions';
import DialogContent from '@mui/material/DialogContent';
import DialogTitle from '@mui/material/DialogTitle';
import IconButton from '@mui/material/IconButton';
import type { Theme } from '@mui/material/styles';
import CloseIcon from '@mui/icons-material/Close';
import type { ModalProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiButton } from './MuiButton';

/** 444, 600 and 900 pixels. */
const MAX_WIDTH = { small: 'xs', medium: 'sm', large: 'md', fullscreen: false } as const;

/** The test id belongs to the element with the role and the focus; the one around it covers the whole page. */
export const testIdOf = (testId: string | undefined) => ({ 'data-testid': testId });

/** What is left beside a dialog: MUI leaves 32 px on each side, too much of a phone. */
const ON_A_PHONE = (theme: Theme) => ({
  [theme.breakpoints.down('sm')]: { margin: '16px', width: 'calc(100% - 32px)', maxHeight: 'calc(100% - 32px)' },
});

export const MuiModal: FC<ModalProps> = ({
  open,
  title,
  size = 'medium',
  closeOnOverlayClick = true,
  closeOnEscape = true,
  showCloseButton = true,
  centered = true,
  width,
  footer,
  confirmText = 'OK',
  cancelText = 'Cancel',
  showCancel = true,
  confirmLoading = false,
  onClose,
  onConfirm,
  onCancel,
  afterOpen,
  afterClose,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const fullScreen = size === 'fullscreen';
  const partId = (part: string): string | undefined => (testId ? `${testId}-${part}` : undefined);

  return (
    <Dialog
      open={open}
      onClose={(_event, reason) => {
        if (reason === 'backdropClick' ? closeOnOverlayClick : closeOnEscape) {
          onClose();
        }
      }}
      fullScreen={fullScreen}
      fullWidth={!fullScreen}
      maxWidth={MAX_WIDTH[size]}
      sx={centered ? undefined : { '& .MuiDialog-container': { alignItems: 'flex-start' } }}
      slotProps={{
        transition: {
          onEntered: () => afterOpen?.(),
          onExited: () => afterClose?.(),
          // MUI puts a focus that got lost on the element around the dialog, which has no name.
          onFocus: ({ target, currentTarget }: FocusEvent) => target === currentTarget && (target.firstElementChild as HTMLElement).focus(),
        },
        paper: {
          ...testIdOf(testId),
          className,
          style: { ...(width === undefined ? undefined : { width, maxWidth: 'calc(100% - 32px)' }), ...style },
          sx: fullScreen ? undefined : ON_A_PHONE,
        },
      }}
    >
      {(title || showCloseButton) && (
        <Box sx={{ display: 'flex', alignItems: 'center', pr: 1.5 }}>
          <DialogTitle sx={{ flex: 1, p: 2, minWidth: 0, overflowWrap: 'anywhere' }}>{title}</DialogTitle>
          {showCloseButton && (
            <IconButton aria-label="Close" onClick={() => onClose()} data-testid={partId('close')}>
              <CloseIcon />
            </IconButton>
          )}
        </Box>
      )}
      <DialogContent dividers sx={{ p: 2 }}>{children}</DialogContent>
      {footer !== null && (
        <DialogActions disableSpacing sx={{ flexWrap: 'wrap', gap: 1, px: 2, py: 1.5 }}>
          {footer ?? (
            <>
              {showCancel && (
                <MuiButton variant="text" onClick={() => (onCancel ?? onClose)()} data-testid={partId('cancel')}>
                  {cancelText}
                </MuiButton>
              )}
              {onConfirm && (
                <MuiButton loading={confirmLoading} onClick={() => onConfirm()} data-testid={partId('submit')}>
                  {confirmText}
                </MuiButton>
              )}
            </>
          )}
        </DialogActions>
      )}
    </Dialog>
  );
};

export default MuiModal;
