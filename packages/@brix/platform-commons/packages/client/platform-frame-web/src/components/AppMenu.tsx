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
/**
 * @file AppMenu Component
 * @description The entries of a console, in the sidebar of a computer and in the drawer of a phone
 * @module @brix-sdk/platform-frame-web/components/AppMenu
 */

import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { useUI } from '@brix-sdk/runtime-sdk-react';

/**
 * Menu item definition
 */
export interface SidebarMenuItem {
  /** Menu unique identifier */
  key: string;
  /** Menu display name */
  label: string;
  /** Menu icon (optional) */
  icon?: string;
  /** Route path (optional, for leaf nodes) */
  path?: string;
  /** Submenu items (optional) */
  children?: SidebarMenuItem[];
  /** Whether hidden (optional) */
  hidden?: boolean;
  /** Sort weight (optional) */
  order?: number;
}

export interface AppMenuProps {
  /** Menu items list */
  menuItems: SidebarMenuItem[];
  /** Current route path */
  currentPath: string;
  /** Whether only the icons show */
  collapsed?: boolean;
  /** Whether menus are loading */
  loading?: boolean;
  /** Navigation callback */
  onNavigate: (path: string) => void;
}

/** The entry of a page, and the groups around it. */
function findEntry(
  items: readonly SidebarMenuItem[],
  path: string,
  groups: readonly string[] = [],
): { readonly key: string; readonly groups: readonly string[] } | undefined {
  for (const item of items) {
    if (item.path === path) {
      return { key: item.key, groups };
    }
    const inside = item.children && findEntry(item.children, path, [...groups, item.key]);
    if (inside) {
      return inside;
    }
  }
  return undefined;
}

export function AppMenu({ menuItems, currentPath, collapsed = false, loading = false, onNavigate }: AppMenuProps): ReactNode {
  const { Menu, Spin } = useUI();
  const entry = useMemo(() => findEntry(menuItems, currentPath), [menuItems, currentPath]);
  const [openGroups, setOpenGroups] = useState<string[]>(() => [...(entry?.groups ?? [])]);

  // The groups of a page open with it, also when the menu comes later than the page.
  const around = JSON.stringify(entry?.groups ?? []);
  useEffect(() => {
    setOpenGroups((open) => [...new Set([...open, ...(JSON.parse(around) as string[])])]);
  }, [around]);

  if (loading) {
    return <div style={{ display: 'grid', placeItems: 'center', height: 100 }}><Spin /></div>;
  }
  return (
    <Menu
      items={menuItems}
      selectedKey={entry?.key}
      expandedKeys={openGroups}
      onExpand={setOpenGroups}
      onSelect={(_key, item) => {
        if (item.path) {
          onNavigate(item.path);
        }
      }}
      collapsed={collapsed}
    />
  );
}

export default AppMenu;
