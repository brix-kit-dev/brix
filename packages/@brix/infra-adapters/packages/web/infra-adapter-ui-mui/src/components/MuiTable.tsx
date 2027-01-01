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
import type { FC, Key, KeyboardEvent, ReactNode } from 'react';
import Box from '@mui/material/Box';
import Checkbox from '@mui/material/Checkbox';
import CircularProgress from '@mui/material/CircularProgress';
import Radio from '@mui/material/Radio';
import Table from '@mui/material/Table';
import TableBody from '@mui/material/TableBody';
import TableCell from '@mui/material/TableCell';
import TableContainer from '@mui/material/TableContainer';
import TableHead from '@mui/material/TableHead';
import TableRow from '@mui/material/TableRow';
import TableSortLabel from '@mui/material/TableSortLabel';
import type { SortOrder, TableColumn, TableProps } from '@brix-sdk/runtime-sdk-api-web';

// The contract does not know the type of a row here: an adapter draws the tables of every page.
type Row = any;

const NEXT: Record<NonNullable<SortOrder> | 'none', SortOrder> = { none: 'ascend', ascend: 'descend', descend: null };
const TOLD = { ascend: 'asc', descend: 'desc' } as const;

function valueOf(row: Row, path: TableColumn<Row>['dataIndex']): unknown {
  return path === undefined ? undefined : String(path).split('.').reduce((value, key) => value?.[key], row);
}

/** A column that stays while the others move under it. */
const fixed = ({ fixed: side }: TableColumn<Row>, zIndex: number) => side && { position: 'sticky', [side]: 0, zIndex, bgcolor: 'background.paper' };
const extent = ({ width, minWidth }: TableColumn<Row>) => ({ width, minWidth });

export const MuiTable: FC<TableProps<Row>> = ({
  columns,
  dataSource,
  rowKey,
  loading = false,
  size = 'medium',
  bordered = false,
  striped = false,
  stickyHeader = false,
  maxHeight,
  rowSelection,
  sortState,
  onSort,
  onRowClick,
  emptyText = 'No Data',
  style,
  className,
  'data-testid': testId,
}) => {
  const keyOf = (row: Row): Key => (typeof rowKey === 'function' ? rowKey(row) : row[rowKey]);
  const chosen = rowSelection?.selectedRowKeys ?? [];
  const choose = (keys: Key[]): void => rowSelection?.onChange?.(keys, dataSource.filter((row) => keys.includes(keyOf(row))));
  const open = dataSource.filter((row) => !rowSelection?.getCheckboxProps?.(row).disabled).map(keyOf);
  const all = open.length > 0 && open.every((key) => chosen.includes(key));
  const Mark = rowSelection?.type === 'radio' ? Radio : Checkbox;
  const width = columns.length + (rowSelection ? 1 : 0);

  const toggle = (key: Key): void => {
    if (rowSelection?.type === 'radio') {
      choose([key]);
    } else {
      choose(chosen.includes(key) ? chosen.filter((one) => one !== key) : [...chosen, key]);
    }
  };

  const title = (column: TableColumn<Row>): ReactNode => {
    if (!column.sortable) {
      return column.title;
    }
    const order = sortState?.columnKey === column.key ? sortState.order : null;
    return (
      <TableSortLabel
        active={order !== null}
        direction={order ? TOLD[order] : 'asc'}
        onClick={() => onSort?.({ columnKey: column.key, order: NEXT[order ?? 'none'] })}
      >
        {column.title}
      </TableSortLabel>
    );
  };
  const sorted = (column: TableColumn<Row>) => (
    column.sortable && sortState?.columnKey === column.key && sortState.order ? TOLD[sortState.order] : false
  );

  const content = (column: TableColumn<Row>, row: Row, index: number): ReactNode => {
    const value = valueOf(row, column.dataIndex);
    const drawn = column.render ? column.render(value, row, index) : value as ReactNode;
    return column.ellipsis
      ? <Box component="span" style={{ maxWidth: column.width ?? 240 }} sx={{ display: 'block', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{drawn}</Box>
      : drawn;
  };

  return (
    <Box style={style} className={className} data-testid={testId} sx={{ position: 'relative' }}>
      <TableContainer style={{ maxHeight }}>
        <Table
          stickyHeader={stickyHeader}
          size={size === 'small' ? 'small' : 'medium'}
          aria-busy={loading || undefined}
          sx={{
            // On a phone each column is as wide as what is in it, up to a limit, and the table moves sideways in its box.
            width: { xs: 'max-content', sm: '100%' },
            minWidth: '100%',
            '& td': { maxWidth: { xs: 240, sm: 'none' } },
            '& th': { whiteSpace: 'nowrap' },
            ...(bordered && { '& th, & td': { border: 1, borderColor: 'divider' } }),
          }}
        >
          <TableHead>
            <TableRow>
              {rowSelection && (
                <TableCell padding="checkbox">
                  {rowSelection.type !== 'radio' && (
                    <Checkbox
                      checked={all}
                      indeterminate={!all && open.some((key) => chosen.includes(key))}
                      disabled={open.length === 0}
                      onChange={() => choose([...chosen.filter((key) => !open.includes(key)), ...(all ? [] : open)])}
                      slotProps={{ input: { 'aria-label': 'Select all rows' } }}
                    />
                  )}
                </TableCell>
              )}
              {columns.map((column) => (
                <TableCell key={column.key} align={column.align} sortDirection={sorted(column)} style={extent(column)} sx={fixed(column, 3)}>
                  {title(column)}
                </TableCell>
              ))}
            </TableRow>
          </TableHead>
          <TableBody>
            {dataSource.length === 0 && (
              <TableRow>
                <TableCell colSpan={width} align="center" sx={{ height: 120, color: 'text.secondary' }}>{!loading && emptyText}</TableCell>
              </TableRow>
            )}
            {dataSource.map((row, index) => {
              const key = keyOf(row);
              const press = onRowClick && (() => onRowClick(row, index));
              return (
                <TableRow
                  key={key}
                  hover
                  selected={chosen.includes(key)}
                  sx={{ cursor: press && 'pointer', ...(striped && index % 2 === 1 && { bgcolor: 'action.hover' }) }}
                  {...(press && {
                    onClick: press,
                    tabIndex: 0,
                    onKeyDown: (event: KeyboardEvent) => event.key === 'Enter' && event.target === event.currentTarget && press(),
                  })}
                >
                  {rowSelection && (
                    <TableCell padding="checkbox" onClick={(event) => event.stopPropagation()}>
                      <Mark
                        checked={chosen.includes(key)}
                        onChange={() => toggle(key)}
                        {...rowSelection.getCheckboxProps?.(row)}
                        slotProps={{ input: { 'aria-label': `Select row ${index + 1}` } }}
                      />
                    </TableCell>
                  )}
                  {columns.map((column) => (
                    <TableCell key={column.key} align={column.align} style={extent(column)} sx={fixed(column, 1)}>
                      {content(column, row, index)}
                    </TableCell>
                  ))}
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      </TableContainer>
      {loading && (
        <Box sx={{ position: 'absolute', inset: 0, zIndex: 4, display: 'grid', placeItems: 'center' }}>
          <Box sx={{ position: 'absolute', inset: 0, bgcolor: 'background.paper', opacity: 0.7 }} />
          <CircularProgress aria-label="Loading" sx={{ position: 'relative' }} />
        </Box>
      )}
    </Box>
  );
};

export default MuiTable;
