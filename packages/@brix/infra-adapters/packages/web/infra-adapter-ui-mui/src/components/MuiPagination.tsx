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
import type { FC, KeyboardEvent } from 'react';
import Box from '@mui/material/Box';
import MenuItem from '@mui/material/MenuItem';
import Pagination from '@mui/material/Pagination';
import TextField from '@mui/material/TextField';
import Typography from '@mui/material/Typography';
import useMediaQuery from '@mui/material/useMediaQuery';
import type { Theme } from '@mui/material/styles';
import type { PaginationProps } from '@brix-sdk/runtime-sdk-api-web';

export const MuiPagination: FC<PaginationProps> = ({
  current,
  total,
  pageSize = 10,
  pageSizeOptions = [10, 20, 50, 100],
  showSizeChanger = false,
  showQuickJumper = false,
  showTotal,
  size = 'medium',
  simple = false,
  disabled = false,
  hideOnSinglePage = false,
  onChange,
  onPageSizeChange,
  style,
  className,
  'data-testid': testId,
}) => {
  const narrow = useMediaQuery((theme: Theme) => theme.breakpoints.down('sm'));
  const pages = Math.ceil(total / pageSize);
  if (hideOnSinglePage && pages <= 1) {
    return null;
  }

  const jump = (event: KeyboardEvent<HTMLDivElement>): void => {
    const input = event.target as HTMLInputElement;
    const page = Number.parseInt(input.value, 10);
    if (event.key === 'Enter' && page >= 1 && page <= pages) {
      onChange(page);
      input.value = '';
    }
  };

  return (
    <Box
      style={style}
      className={className}
      data-testid={testId}
      sx={{ display: 'flex', alignItems: 'center', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 2 }}
    >
      {showTotal && (
        <Typography variant="body2" color="text.secondary" component="div">
          {showTotal(total, [total ? (current - 1) * pageSize + 1 : 0, Math.min(current * pageSize, total)])}
        </Typography>
      )}
      <Pagination
        count={pages}
        page={current}
        onChange={(_event, page) => {
          if (page !== current) {
            onChange(page);
          }
        }}
        size={size}
        disabled={disabled}
        showFirstButton={!simple && !narrow}
        showLastButton={!simple && !narrow}
        siblingCount={simple || narrow ? 0 : 1}
        boundaryCount={simple ? 0 : 1}
      />
      {showSizeChanger && (
        <TextField
          select
          size="small"
          disabled={disabled}
          value={pageSize}
          onChange={(event) => onPageSizeChange?.(Number(event.target.value))}
          slotProps={{ select: { SelectDisplayProps: { 'aria-label': 'Page size' } } }}
        >
          {[...new Set([...pageSizeOptions, pageSize])].sort((a, b) => a - b).map((option) => (
            <MenuItem key={option} value={option}>{option} / page</MenuItem>
          ))}
        </TextField>
      )}
      {showQuickJumper && (
        <TextField
          type="number"
          size="small"
          placeholder="Go to"
          disabled={disabled}
          onKeyDown={jump}
          slotProps={{ htmlInput: { min: 1, max: pages, 'aria-label': 'Go to page' } }}
          sx={{ width: 90 }}
        />
      )}
    </Box>
  );
};

export default MuiPagination;
