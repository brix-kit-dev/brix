/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/** @file The parts of the UI adapter that only show something, for the page tests: plain elements with their roles. */

import type { ReactNode } from 'react';
import type { EmptyProps, SpinProps, TableProps } from '@brix-sdk/runtime-sdk-api-web';

interface ChildrenProps {
  children?: ReactNode;
}

function Table({ columns, dataSource, rowKey }: TableProps) {
  const keyOf = rowKey as (row: unknown) => string | number;
  return (
    <table>
      <thead><tr>{columns.map((column) => <th key={column.key}>{column.title}</th>)}</tr></thead>
      <tbody>
        {dataSource.map((row, index) => (
          <tr key={keyOf(row)}>
            {columns.map((column) => <td key={column.key}>{column.render?.(undefined, row, index)}</td>)}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

export const shown = {
  Alert: ({ children }: ChildrenProps) => <div role="alert">{children}</div>,
  Card: ({ children }: ChildrenProps) => <div>{children}</div>,
  Empty: ({ description }: EmptyProps) => <p>{description}</p>,
  Spin: ({ tip }: SpinProps) => <p>{tip}</p>,
  Table,
  Tag: ({ children }: ChildrenProps) => <span>{children}</span>,
};
