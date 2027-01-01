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
import { useState, type FC } from 'react';
import Alert from '@mui/material/Alert';
import AlertTitle from '@mui/material/AlertTitle';
import Collapse from '@mui/material/Collapse';
import IconButton from '@mui/material/IconButton';
import CloseIcon from '@mui/icons-material/Close';
import type { AlertProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';

/** A warning and an error are read out at once, the others when the reader is done. */
export const MuiAlert: FC<AlertProps> = ({
  severity = 'info',
  variant = 'standard',
  title,
  icon,
  closable = false,
  onClose,
  action,
  showIcon = true,
  banner = false,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const [open, setOpen] = useState(true);
  return (
    <Collapse in={open} unmountOnExit>
      <Alert
        role={severity === 'error' || severity === 'warning' ? 'alert' : 'status'}
        severity={severity}
        variant={variant}
        icon={showIcon && icon !== false ? (icon && <MuiIcon name={icon} size="small" />) || undefined : false}
        action={(action || closable) && (
          <>
            {action}
            {closable && (
              <IconButton
                aria-label="Close"
                color="inherit"
                size="small"
                onClick={() => {
                  setOpen(false);
                  onClose?.();
                }}
              >
                <CloseIcon fontSize="inherit" />
              </IconButton>
            )}
          </>
        )}
        sx={banner ? { borderRadius: 0, width: '100%', justifyContent: 'center' } : undefined}
        style={style}
        className={className}
        data-testid={testId}
      >
        {title && <AlertTitle>{title}</AlertTitle>}
        {children}
      </Alert>
    </Collapse>
  );
};

export default MuiAlert;
