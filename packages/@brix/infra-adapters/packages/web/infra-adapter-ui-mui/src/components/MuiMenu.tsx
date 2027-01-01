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
import { useState, type FC, type ReactNode } from 'react';
import Collapse from '@mui/material/Collapse';
import List from '@mui/material/List';
import type { MenuItem, MenuProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiMenuItem } from './MuiMenuItem';

const inOrder = (items: readonly MenuItem[]): MenuItem[] => (
  [...items].sort((a, b) => (a.order ?? Infinity) - (b.order ?? Infinity) || 0)
);

/** The way through the application: a list of entries, in which a group opens and closes. */
export const MuiMenu: FC<MenuProps> = ({
  items,
  selectedKey,
  expandedKeys,
  defaultExpandedKeys = [],
  onSelect,
  onExpand,
  collapsed = false,
  style,
  className,
}) => {
  const [ownKeys, setOwnKeys] = useState(defaultExpandedKeys);
  const open = expandedKeys ?? ownKeys;

  const toggle = (key: string): void => {
    const next = open.includes(key) ? open.filter((one) => one !== key) : [...open, key];
    setOwnKeys(next);
    onExpand?.(next);
  };

  const list = (entries: readonly MenuItem[], depth: number): ReactNode => (
    <List disablePadding>
      {inOrder(entries).map((item) => {
        const expanded = item.children?.length ? open.includes(item.key) : undefined;
        return (
          <MuiMenuItem
            key={item.key}
            item={item}
            depth={depth}
            collapsed={collapsed}
            selected={item.key === selectedKey}
            expanded={expanded}
            onClick={() => (expanded === undefined ? onSelect?.(item.key, item) : toggle(item.key))}
          >
            {expanded !== undefined && <Collapse in={expanded} unmountOnExit>{list(item.children ?? [], depth + 1)}</Collapse>}
          </MuiMenuItem>
        );
      })}
    </List>
  );

  return <nav style={style} className={className}>{list(items, 0)}</nav>;
};

export default MuiMenu;
