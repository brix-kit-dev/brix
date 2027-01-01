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
 * @file AppSidebar Component
 * @description The panel beside the page of a computer: the name of the product, and the menu
 * @module @brix-sdk/platform-frame-web/components/AppSidebar
 */

import type { ReactNode } from 'react';
import { useTheme } from '@brix-sdk/runtime-sdk-react';
import { AppMenu, type AppMenuProps, type SidebarMenuItem } from './AppMenu';
import { withAlpha } from './styleUtils';

export type { SidebarMenuItem };

export interface AppSidebarProps extends AppMenuProps {
  /** Whether collapsed */
  collapsed: boolean;
  /** Branding configuration (optional) */
  branding?: {
    /** Application name */
    appName?: string;
    /** Logo URL (optional) */
    logo?: string;
    /** Theme color */
    primaryColor?: string;
  };
}

/** The sidebar of a console on a computer. On a phone the same menu is in a drawer. */
export function AppSidebar({ collapsed, branding, ...menu }: AppSidebarProps): ReactNode {
  const { tokens } = useTheme();
  const primaryColor = branding?.primaryColor ?? tokens.colors.brand.primary;
  const appName = branding?.appName || 'Brix Platform';
  const mark = { width: 32, height: 32, flexShrink: 0, borderRadius: 10 } as const;

  return (
    <div
      style={{
        height: '100%',
        boxSizing: 'border-box',
        display: 'flex',
        flexDirection: 'column',
        overflow: 'hidden',
        background: tokens.colors.surface.card,
        color: tokens.colors.text.primary,
        border: `1px solid ${withAlpha(tokens.colors.text.primary, 0.08)}`,
        borderRadius: `calc(${tokens.shape.lg} + ${tokens.space.sm})`,
        boxShadow:
          `0 1px 2px ${withAlpha(tokens.colors.text.primary, 0.04)}, ` +
          `0 8px 24px ${withAlpha(tokens.colors.text.primary, 0.04)}`,
      }}
    >
      <div
        style={{
          height: 64,
          flexShrink: 0,
          display: 'flex',
          alignItems: 'center',
          justifyContent: collapsed ? 'center' : 'flex-start',
          gap: 12,
          padding: collapsed ? 0 : '0 20px',
          borderBottom: `1px solid ${withAlpha(tokens.colors.text.primary, 0.06)}`,
        }}
      >
        {branding?.logo ? (
          <img src={branding.logo} alt={collapsed ? appName : ''} style={mark} />
        ) : (
          <div
            aria-hidden
            style={{
              ...mark,
              display: 'grid',
              placeItems: 'center',
              background: primaryColor,
              color: tokens.colors.brand.primaryContrast,
              fontSize: 14,
              fontWeight: 700,
            }}
          >
            {appName.charAt(0).toUpperCase()}
          </div>
        )}
        {!collapsed && (
          <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', fontSize: 18, fontWeight: 800 }}>
            {appName}
          </span>
        )}
      </div>

      <div style={{ flex: 1, overflowX: 'hidden', overflowY: 'auto', padding: '8px 0' }}>
        <AppMenu collapsed={collapsed} {...menu} />
      </div>
    </div>
  );
}

export default AppSidebar;
