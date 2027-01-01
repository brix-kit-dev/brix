/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import type { ReactNode } from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { PaginationProps, TableColumn, TableProps } from '@brix-sdk/runtime-sdk-api-web';
import type { TenantMemberDto, TenantMemberPageDto } from '../types';
import { TenantMemberPage } from './TenantMemberPage';

const request = vi.hoisted(() => vi.fn());

interface ButtonProps { children: ReactNode; onClick?: () => void; disabled?: boolean }
interface ChildrenProps { children?: ReactNode }

function Table({ columns, dataSource, rowKey, emptyText }: TableProps) {
  const rows = dataSource as Record<string, unknown>[];
  return (
    <table>
      <thead><tr>{columns.map((column) => <th key={column.key}>{column.title}</th>)}</tr></thead>
      <tbody>
        {rows.length === 0 ? <tr><td>{emptyText}</td></tr> : null}
        {rows.map((row, index) => (
          <tr key={String(row[rowKey as string])}>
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

vi.mock('@brix-sdk/runtime-sdk-react', async (original) => ({
  ...(await original<typeof import('@brix-sdk/runtime-sdk-react')>()),
  useHttp: () => http,
  useUI: () => ui,
}));

const http = { request };
const ui = {
  Alert: ({ children }: ChildrenProps) => <div role="alert">{children}</div>,
  Button: ({ children, onClick, disabled }: ButtonProps) => (
    <button type="button" onClick={onClick} disabled={disabled}>{children}</button>
  ),
  Card: ({ children }: ChildrenProps) => <section>{children}</section>,
  Pagination,
  Skeleton: () => <div role="progressbar" aria-label="正在读取" />,
  Stack: ({ children }: ChildrenProps) => <div>{children}</div>,
  Table,
  Tag: ({ children }: ChildrenProps) => <b>{children}</b>,
  Typography: ({ children }: ChildrenProps) => <p>{children}</p>,
};

const owner: TenantMemberDto = {
  memberId: '7', email: 'owner@example.test', memberType: 'OWNER', status: 'ACTIVE', joinedAt: '2027-01-01T04:00:00Z', self: true,
};
const colleague: TenantMemberDto = {
  memberId: '8', email: 'colleague@example.test', memberType: 'MEMBER', status: 'DISABLED', joinedAt: '2027-01-02T04:00:00Z', self: false,
};
const page = (over: Partial<TenantMemberPageDto> = {}) => ({
  data: { scope: 'TENANT', items: [owner, colleague], page: 1, size: 20, total: 2, ...over },
});

const lines = (): string[] => screen.getAllByRole('row').slice(1)
  .map((row) => within(row).getAllByRole('cell').map((cell) => cell.textContent).join(' | '));
const press = (name: string): void => { fireEvent.click(screen.getByRole('button', { name })); };

describe('TenantMemberPage', () => {
  afterEach(() => {
    cleanup();
    vi.resetAllMocks();
  });

  it('lists the members in Chinese and says which one is looking', async () => {
    request.mockResolvedValue(page());

    render(<TenantMemberPage />);

    expect(screen.getByRole('progressbar')).toBeTruthy();
    await screen.findByText('owner@example.test');
    expect(lines()).toEqual([
      'owner@example.test 您 | 所有者 | 使用中 | 2027/1/1',
      'colleague@example.test | 成员 | 已停用 | 2027/1/2',
    ]);
    expect(screen.getByText('共 2 人')).toBeTruthy();
    expect(screen.queryByRole('navigation'), 'one page needs no way to another').toBeNull();
    expect(request.mock.calls).toEqual([[{
      url: '/tenant/members', method: 'GET', params: { page: 1, size: 20 }, headers: { 'Cache-Control': 'no-cache' },
    }]]);
  });

  it('tells whoever sees only themselves that there may be others', async () => {
    request.mockResolvedValue(page({ scope: 'SELF', items: [{ ...colleague, status: 'ACTIVE', self: true }], total: 1 }));

    render(<TenantMemberPage />);

    expect(await screen.findByText('这里只列出您自己。要看其他成员，请找租户的所有者或管理员。')).toBeTruthy();
    expect(screen.queryByText('共 1 人')).toBeNull();
  });

  it('goes to the next page', async () => {
    request.mockResolvedValueOnce(page({ total: 21 }))
      .mockResolvedValueOnce(page({ items: [{ ...colleague, memberId: '28', email: 'last@example.test' }], page: 2, total: 21 }));
    render(<TenantMemberPage />);
    await screen.findByRole('navigation', { name: '第 1 页，共 2 页' });

    press('下一页');

    expect(await screen.findByText('last@example.test')).toBeTruthy();
    expect(screen.getByRole('navigation', { name: '第 2 页，共 2 页' })).toBeTruthy();
    expect(request.mock.calls[1]?.[0]).toMatchObject({ params: { page: 2, size: 20 } });
  });

  it('goes to the last page when the one it is on is gone', async () => {
    request.mockResolvedValueOnce(page({ total: 41 })).mockResolvedValueOnce(page({ page: 2, total: 41 }))
      .mockResolvedValueOnce(page({ items: [], page: 2, total: 20 })).mockResolvedValueOnce(page({ total: 20 }));
    render(<TenantMemberPage />);
    press(await screen.findByRole('button', { name: '下一页' }).then(() => '下一页'));
    await screen.findByRole('navigation', { name: '第 2 页，共 3 页' });

    press('刷新');

    expect(await screen.findByText('共 20 人')).toBeTruthy();
    await waitFor(() => expect(lines()).toHaveLength(2));
    expect(request.mock.calls.map(([call]) => call.params.page)).toEqual([1, 2, 2, 1]);
  });

  it('keeps the list while it looks again', async () => {
    request.mockResolvedValueOnce(page()).mockReturnValueOnce(new Promise(() => undefined));
    render(<TenantMemberPage />);
    await screen.findByText('owner@example.test');

    press('刷新');

    await waitFor(() => expect(request).toHaveBeenCalledTimes(2));
    expect(screen.getByText('owner@example.test')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('button', { name: '刷新' }).disabled).toBe(true);
  });

  it('says in Chinese what went wrong, with what the operators look for, and tries again', async () => {
    const failure = Object.assign(new Error('HTTP 503'), {
      name: 'HttpError', status: 503, response: { errorCode: 'persistence.unavailable', traceId: 'abc' },
    });
    request.mockRejectedValueOnce(failure).mockResolvedValueOnce(page());
    render(<TenantMemberPage />);

    expect((await screen.findByRole('alert')).textContent)
      .toBe('看不到成员名单。服务器没有做成。请稍后再试。（persistence.unavailable，追踪号 abc）再试一次');
    press('再试一次');

    expect(await screen.findByText('owner@example.test')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('shows what it has no word for as it is', async () => {
    request.mockResolvedValue(page({
      items: [{ ...colleague, memberType: 'AUDITOR', status: 'PAUSED', email: undefined }], total: 1,
    }));

    render(<TenantMemberPage />);

    await screen.findByText('AUDITOR');
    expect(lines()).toEqual(['账号已经不在了 | AUDITOR | PAUSED | 2027/1/2']);
  });
});
