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
import { useContext, useId, useRef, type FC, type FormEvent, type ReactNode } from 'react';
import Box from '@mui/material/Box';
import CircularProgress from '@mui/material/CircularProgress';
import FormHelperText from '@mui/material/FormHelperText';
import FormLabel from '@mui/material/FormLabel';
import IconButton from '@mui/material/IconButton';
import CheckCircleIcon from '@mui/icons-material/CheckCircle';
import ErrorIcon from '@mui/icons-material/Error';
import HelpOutlinedIcon from '@mui/icons-material/HelpOutlined';
import WarningIcon from '@mui/icons-material/Warning';
import type { FormComponentType, FormItemProps, FormProps, ValidateStatus } from '@brix-sdk/runtime-sdk-api-web';
import { useForm } from '@brix-sdk/runtime-sdk-react';
import { FormContext, FormItemContext } from '../internal/form';
import { MuiPopover } from './MuiPopover';

const FIELD = 'input:not([type="hidden"]), textarea, [role="combobox"], button';

const FEEDBACK: Record<ValidateStatus, { color: string; icon: ReactNode }> = {
  success: { color: 'success.main', icon: <CheckCircleIcon fontSize="small" color="success" /> },
  warning: { color: 'warning.main', icon: <WarningIcon fontSize="small" color="warning" /> },
  error: { color: 'error.main', icon: <ErrorIcon fontSize="small" color="error" /> },
  validating: { color: 'text.secondary', icon: <CircularProgress size={16} aria-hidden /> },
};

const Form: FC<FormProps> = ({
  layout = 'vertical',
  labelWidth,
  labelAlign = 'right',
  size,
  disabled = false,
  requiredMark = true,
  colon = false,
  onSubmit,
  style,
  className,
  'data-testid': testId,
  children,
}) => (
  <FormContext.Provider value={{ layout, labelWidth, labelAlign, size, disabled, requiredMark, colon }}>
    <Box
      component="form"
      onSubmit={(event: FormEvent<HTMLFormElement>) => {
        event.preventDefault();
        onSubmit?.(event);
      }}
      sx={layout === 'inline' ? { display: 'flex', flexWrap: 'wrap', gap: 2, alignItems: 'flex-start' } : undefined}
      style={style}
      className={className}
      data-testid={testId}
    >
      {children}
    </Box>
  </FormContext.Provider>
);

/** The state of a form is the same for every adapter: it comes from the SDK. */
export const MuiForm: FormComponentType<FormProps> = Object.assign(
  (props: FormProps) => <Form {...props} />,
  { displayName: 'MuiForm', useForm },
);

/** One field of a form. It names and describes the field inside; beside each other only where the screen is wide enough. */
export const MuiFormItem: FC<FormItemProps> = ({
  label,
  labelWidth,
  required = false,
  validateStatus,
  hasFeedback = false,
  helperText,
  extra,
  tooltip,
  noStyle = false,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const form = useContext(FormContext);
  const id = useId();
  const field = useRef<HTMLDivElement>(null);
  const error = validateStatus === 'error';

  if (noStyle) {
    return <>{children}</>;
  }

  const beside = form.layout === 'horizontal';
  return (
    <Box
      style={style}
      className={className}
      data-testid={testId}
      sx={{
        display: 'flex',
        flexDirection: beside ? { xs: 'column', sm: 'row' } : 'column',
        gap: beside ? { xs: 0.5, sm: 1.5 } : 0.5,
        mb: form.layout === 'inline' ? 0 : 3,
      }}
    >
      {(label || tooltip) && (
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            flexShrink: 0,
            ...(beside && {
              width: { sm: labelWidth ?? form.labelWidth },
              minHeight: { sm: 40 },
              justifyContent: { sm: form.labelAlign === 'right' ? 'flex-end' : 'flex-start' },
            }),
          }}
        >
          {label && (
            <FormLabel
              component="div"
              id={`${id}-label`}
              required={required && form.requiredMark}
              disabled={form.disabled}
              error={error}
              onClick={() => field.current?.querySelector<HTMLElement>(FIELD)?.focus()}
            >
              {label}
              {form.colon && <span aria-hidden>:</span>}
            </FormLabel>
          )}
          {tooltip && (
            <MuiPopover content={tooltip} trigger={['hover', 'focus']}>
              <IconButton size="small" aria-label="Help"><HelpOutlinedIcon fontSize="inherit" /></IconButton>
            </MuiPopover>
          )}
        </Box>
      )}
      <Box sx={{ flex: 1, minWidth: 0 }}>
        <Box ref={field} sx={{ display: 'flex', alignItems: 'center', gap: 1 }}>
          <FormItemContext.Provider
            value={{
              labelId: label ? `${id}-label` : undefined,
              helpId: helperText || extra ? `${id}-help` : undefined,
              required,
              error,
            }}
          >
            {children}
          </FormItemContext.Provider>
          {hasFeedback && validateStatus && FEEDBACK[validateStatus].icon}
        </Box>
        {(helperText || extra) && (
          <div id={`${id}-help`}>
            {helperText && (
              <FormHelperText component="div" sx={validateStatus && { color: FEEDBACK[validateStatus].color }}>
                {helperText}
              </FormHelperText>
            )}
            {extra && <FormHelperText component="div">{extra}</FormHelperText>}
          </div>
        )}
      </Box>
    </Box>
  );
};

export default MuiForm;
