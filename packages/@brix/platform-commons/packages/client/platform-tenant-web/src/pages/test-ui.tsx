/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file The UI adapter of the page tests: plain elements with the roles and names that a reader of the page finds. */

import type { ReactNode } from 'react';
import { fireEvent, screen, within } from '@testing-library/react';
import type {
  InputProps, ModalProps, PaginationProps, SelectProps, TableColumn, TableProps,
} from '@brix-sdk/runtime-sdk-api-web';

interface ButtonProps { children: ReactNode; onClick?: () => void; disabled?: boolean; loading?: boolean }
interface ChildrenProps { children?: ReactNode }

function Table({ columns, dataSource, rowKey, emptyText }: TableProps) {
  const rows = dataSource as Record<string, unknown>[];
  const id = String(rowKey);
  return (
    <table>
      <thead><tr>{columns.map((column) => <th key={column.key}>{column.title}</th>)}</tr></thead>
      <tbody>
        {rows.length === 0 ? <tr><td>{emptyText}</td></tr> : null}
        {rows.map((row, index) => (
          <tr key={String(row[id])}>
            {columns.map((column: TableColumn) => <td key={column.key}>{column.render?.(undefined, row, index)}</td>)}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function Pagination({ current, total, pageSize = 10, onChange }: PaginationProps) {
  return (
    <nav aria-label={`第 ${current} 页，共 ${Math.ceil(total / pageSize)} 页`}>
      <button type="button" onClick={() => onChange?.(current + 1)}>下一页</button>
    </nav>
  );
}

function Modal({ open, title, children, footer, onClose, showCloseButton = true }: ModalProps) {
  return open ? (
    <div role="dialog" aria-label={String(title)}>
      {showCloseButton ? <button type="button" aria-label="关掉窗口" onClick={onClose} /> : null}
      {children}
      {footer}
    </div>
  ) : null;
}

export const ui = {
  Alert: ({ children }: ChildrenProps) => <div role="alert">{children}</div>,
  Button: ({ children, onClick, disabled, loading }: ButtonProps) => (
    <button type="button" onClick={onClick} disabled={disabled || loading}>{children}</button>
  ),
  Card: ({ children }: ChildrenProps) => <section>{children}</section>,
  Input: ({ label, value, onChange, error, helperText, disabled }: InputProps) => (
    <div>
      <input aria-label={label} value={value} onChange={onChange} aria-invalid={error} disabled={disabled} />
      <small>{helperText}</small>
    </div>
  ),
  Modal,
  Pagination,
  Select: ({ label, options, value, onChange, helperText, disabled }: SelectProps) => (
    <div>
      <select
        aria-label={label}
        value={String(value)}
        onChange={(event) => onChange?.(event.target.value)}
        disabled={disabled}
      >
        {options.map((option) => <option key={option.value} value={option.value}>{option.label}</option>)}
      </select>
      <small>{helperText}</small>
    </div>
  ),
  Skeleton: () => <div role="progressbar" aria-label="正在读取" />,
  Stack: ({ children }: ChildrenProps) => <div>{children}</div>,
  Table,
  Tag: ({ children }: ChildrenProps) => <b>{children}</b>,
  Typography: ({ children }: ChildrenProps) => <p>{children}</p>,
};

/** The rows of a table, each with its cells in one line; the first table of the page unless another one is named. */
export function lines(table = 0): string[] {
  return within(screen.getAllByRole('table')[table]!).getAllByRole('row').slice(1)
    .map((row) => within(row).queryAllByRole('cell').map((cell) => cell.textContent).join(' | '));
}

export function press(name: string): void {
  fireEvent.click(screen.getByRole('button', { name }));
}

/** What the HTTP capability rejects with when a server has answered with a failure. */
export function refused(status: number, errorCode?: string, message = `HTTP ${status}`): Error {
  return Object.assign(new Error(message), {
    name: 'HttpError', status, response: errorCode && { errorCode, traceId: 'abc' },
  });
}
