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
import { useContext, useState, type ChangeEvent, type FC } from 'react';
import FormControlLabel from '@mui/material/FormControlLabel';
import Radio from '@mui/material/Radio';
import RadioGroup from '@mui/material/RadioGroup';
import ToggleButton from '@mui/material/ToggleButton';
import ToggleButtonGroup from '@mui/material/ToggleButtonGroup';
import type { RadioGroupProps, RadioProps } from '@brix-sdk/runtime-sdk-api-web';
import { FormContext, useControl, useFieldAria } from '../internal/form';

declare module '@mui/material/Radio' {
  interface RadioInputSlotPropsOverrides {
    'data-testid'?: string;
  }
}

export const MuiRadio: FC<RadioProps> = ({
  value,
  disabled,
  size,
  style,
  className,
  'data-testid': testId,
  children,
  ...props
}) => {
  const control = useControl(disabled, size);
  const around = { style, className };
  const radio = (
    <Radio
      {...props}
      {...(children ? undefined : around)}
      value={value}
      disabled={control.disabled}
      size={control.fieldSize}
      slotProps={{ input: { 'data-testid': testId } }}
    />
  );
  return children ? <FormControlLabel {...around} value={value} control={radio} label={children} /> : radio;
};

export const MuiRadioGroup: FC<RadioGroupProps> = ({
  value,
  defaultValue,
  options = [],
  optionType = 'default',
  direction = 'horizontal',
  disabled,
  size,
  name,
  onChange,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const form = useContext(FormContext);
  const control = useControl(disabled, size);
  const aria = useFieldAria(false);
  const [ownValue, setOwnValue] = useState(defaultValue);
  const around = { ...aria, style, className, 'data-testid': testId };

  if (optionType === 'button') {
    const chosen = String(value ?? ownValue);
    return (
      <ToggleButtonGroup
        {...around}
        exclusive
        value={chosen}
        onChange={(event, next: string | null) => {
          if (next !== null) {
            setOwnValue(next);
            // The page reads the name and the value of the target, as of a radio.
            onChange?.({ ...event, target: { name, value: next } } as unknown as ChangeEvent<HTMLInputElement>);
          }
        }}
        size={control.size}
        disabled={control.disabled}
        orientation={direction}
      >
        {options.map((option) => (
          <ToggleButton key={option.value} value={String(option.value)} disabled={control.disabled || option.disabled}>
            {option.label}
          </ToggleButton>
        ))}
      </ToggleButtonGroup>
    );
  }

  return (
    <FormContext.Provider value={{ ...form, disabled: control.disabled, size: control.size }}>
      <RadioGroup {...around} value={value} defaultValue={defaultValue} name={name} onChange={onChange} row={direction === 'horizontal'}>
        {options.map((option) => (
          <MuiRadio key={option.value} value={option.value} disabled={option.disabled}>{option.label}</MuiRadio>
        ))}
        {children}
      </RadioGroup>
    </FormContext.Provider>
  );
};

export default MuiRadio;
