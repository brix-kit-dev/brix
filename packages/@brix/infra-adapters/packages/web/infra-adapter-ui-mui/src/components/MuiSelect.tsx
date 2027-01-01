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
import { useContext, useId, useRef, useState, type FC } from 'react';
import Autocomplete from '@mui/material/Autocomplete';
import CircularProgress from '@mui/material/CircularProgress';
import IconButton from '@mui/material/IconButton';
import InputAdornment from '@mui/material/InputAdornment';
import MenuItem from '@mui/material/MenuItem';
import TextField from '@mui/material/TextField';
import ClearIcon from '@mui/icons-material/Clear';
import type { SelectOption, SelectProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';
import { FormItemContext, useControl, useFieldAria } from '../internal/form';

type Value = SelectOption['value'];

const face = (option: SelectOption) => (
  <>
    {option.icon && <MuiIcon name={option.icon} size="small" style={{ marginRight: 8 }} />}
    {option.label}
  </>
);

/** A list to choose from, or a field to search in when it is searchable. Its test id is on the element with the role combobox. */
export const MuiSelect: FC<SelectProps> = ({
  options,
  value: givenValue,
  defaultValue,
  placeholder,
  label,
  helperText,
  error,
  disabled,
  required = false,
  size,
  fullWidth = false,
  multiple = false,
  searchable = false,
  clearable = false,
  name,
  loading = false,
  emptyText,
  onChange,
  onSearch,
  style,
  className,
  'data-testid': testId,
}) => {
  const id = useId();
  const item = useContext(FormItemContext);
  const control = useControl(disabled, size);
  const aria = useFieldAria(Boolean(label), helperText ? `${id}-helper-text` : undefined);
  const combobox = useRef<HTMLInputElement>(null);
  const [ownValue, setOwnValue] = useState(defaultValue);
  const value = givenValue ?? ownValue;

  // A search on the server takes the chosen option out of the list: its label is still needed.
  const seen = useRef(new Map<Value, SelectOption>()).current;
  options.forEach((option) => seen.set(option.value, option));

  const isNothing = value === undefined || (value === '' && !seen.has(''));
  const values = Array.isArray(value) ? value : isNothing ? [] : [value];
  // MUI takes another array for another choice and forgets the text typed, so an equal one stays the same.
  const lastChosen = useRef<SelectOption[]>([]);
  const nowChosen = values.map((one) => seen.get(one) ?? { value: one, label: String(one) });
  if (nowChosen.length !== lastChosen.current.length || nowChosen.some((one, index) => one.value !== lastChosen.current[index]?.value)) {
    lastChosen.current = nowChosen;
  }
  const chosen = lastChosen.current;
  const choose = (next: Value | Value[]): void => {
    setOwnValue(next);
    onChange?.(next);
  };

  const searched = useRef('');
  const search = (text: string): void => {
    if (text !== searched.current) {
      searched.current = text;
      onSearch?.(text);
    }
  };

  const field = { label, helperText, error: error ?? item.error, required, fullWidth };
  const busy = loading && <CircularProgress size={16} color="inherit" aria-hidden />;

  if (searchable) {
    return (
      <>
        <Autocomplete<SelectOption, boolean, boolean>
          id={id}
          options={options}
          value={multiple ? chosen : chosen[0] ?? null}
          multiple={multiple}
          disableCloseOnSelect={multiple}
          disableClearable={!clearable}
          disabled={control.disabled}
          size={control.size}
          fullWidth={fullWidth}
          loading={loading}
          noOptionsText={emptyText}
          getOptionKey={(option) => option.value}
          getOptionDisabled={(option) => option.disabled ?? false}
          isOptionEqualToValue={(option, other) => option.value === other.value}
          onChange={(_event, next) => choose(Array.isArray(next) ? next.map((one) => one.value) : next?.value ?? '')}
          onInputChange={(_event, text, reason) => search(reason === 'input' ? text : '')}
          renderOption={({ key, ...props }, option) => (
            <li key={key} {...props} data-testid={option['data-testid']}>{face(option)}</li>
          )}
          renderInput={(params) => (
            <TextField
              {...params}
              {...field}
              size={control.size}
              placeholder={chosen.length ? undefined : placeholder}
              slotProps={{
                ...params.slotProps,
                input: { ...params.slotProps.input, endAdornment: <>{busy}{params.slotProps.input.endAdornment}</> },
                // The browser sees only the text typed, which is empty while several are chosen.
                htmlInput: {
                  ...params.slotProps.htmlInput, ...aria, required: required && !chosen.length, 'aria-busy': loading, 'data-testid': testId,
                },
              }}
            />
          )}
          slotProps={{ chip: { size: 'small' } }}
          style={style}
          className={className}
        />
        {name && values.map((one) => <input key={one} type="hidden" name={name} value={one} disabled={control.disabled} />)}
      </>
    );
  }

  const canClear = clearable && chosen.some((option) => option.value !== '') && !control.disabled;
  // MUI takes an empty value for none, but it may be an option of the page, such as "any".
  const showsText = Boolean(placeholder) || chosen.length > 0;
  const display = { ...aria, 'aria-busy': loading, 'data-testid': testId };
  return (
    <TextField
      {...field}
      select
      id={id}
      name={name}
      value={multiple ? values : values[0] ?? ''}
      onChange={(event) => choose(event.target.value as unknown as Value | Value[])}
      disabled={control.disabled}
      size={control.size}
      inputRef={combobox}
      slotProps={{
        select: {
          multiple,
          displayEmpty: showsText,
          ...(!label && item.labelId && { labelId: item.labelId }),
          SelectDisplayProps: display,
          renderValue: () => (chosen.length
            ? chosen.map((option) => option.label).join(', ')
            : <span style={{ opacity: 0.6 }}>{placeholder}</span>),
        },
        inputLabel: showsText ? { shrink: true } : {},
        input: {
          endAdornment: (canClear || loading) && (
            <InputAdornment position="end" sx={{ mr: 2 }}>
              {busy}
              {canClear && (
                <IconButton
                  size="small"
                  aria-label="Clear"
                  onClick={() => {
                    choose(multiple ? [] : '');
                    combobox.current?.focus();
                  }}
                >
                  <ClearIcon fontSize="small" />
                </IconButton>
              )}
            </InputAdornment>
          ),
        },
      }}
      style={style}
      className={className}
    >
      {options.map((option) => (
        <MenuItem key={option.value} value={option.value} disabled={option.disabled} data-testid={option['data-testid']}>
          {face(option)}
        </MenuItem>
      ))}
    </TextField>
  );
};

export default MuiSelect;
