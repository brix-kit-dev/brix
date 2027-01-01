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
 * @file AppHeader Component
 * @description The bar above the page: the button of the menu, and who is signed in
 * @module @brix-sdk/platform-frame-web/components/AppHeader
 */

import { useState, type ReactNode } from 'react';
import { useTheme, useUI } from '@brix-sdk/runtime-sdk-react';
import { withAlpha } from './styleUtils';

export interface AppHeaderProps {
  /** Whether the sidebar is collapsed */
  sidebarCollapsed: boolean;
  /** Callback to toggle sidebar collapse state, or to open the drawer in the compact layout */
  onToggleSidebar: () => void;
  /** Username */
  username?: string;
  /** Avatar URL (optional) */
  avatar?: string;
  /** Logout callback */
  onLogout: () => void;
  /** Branding configuration (optional) */
  branding?: {
    /** Application name */
    appName?: string;
    /** Theme color */
    primaryColor?: string;
  };
  /**
   * Compact phone layout: the toggle opens the sidebar drawer and the
   * account button shows only the avatar.
   * @default false
   */
  compact?: boolean;
}

/** The bar above the page. Its buttons and its account card are those of the UI adapter. */
export function AppHeader({
  sidebarCollapsed,
  onToggleSidebar,
  username = 'User',
  avatar,
  onLogout,
  branding,
  compact = false,
}: AppHeaderProps): ReactNode {
  const { tokens } = useTheme();
  const { Avatar, Button, Icon, Popover, Tooltip } = useUI();
  const [accountOpen, setAccountOpen] = useState(false);
  const primaryColor = branding?.primaryColor ?? tokens.colors.brand.primary;
  // A finger needs more room than a mouse.
  const controlSize = compact ? 44 : 40;
  const controlBorder = withAlpha(primaryColor, 0.18);
  const toggleName = compact ? 'Open menu' : sidebarCollapsed ? 'Expand menu' : 'Collapse menu';

  const signOut = (): void => {
    setAccountOpen(false);
    onLogout();
  };

  return (
    <div
      style={{
        height: '100%',
        boxSizing: 'border-box',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'space-between',
        padding: compact ? '0 10px' : '0 18px',
        background: tokens.colors.surface.card,
        color: tokens.colors.layout.headerText,
        border: `1px solid ${withAlpha(tokens.colors.text.primary, 0.08)}`,
        borderRadius: `calc(${tokens.shape.lg} + ${tokens.space.sm})`,
        boxShadow:
          `0 1px 2px ${withAlpha(tokens.colors.text.primary, 0.04)}, ` +
          `0 8px 24px ${withAlpha(tokens.colors.text.primary, 0.04)}`,
      }}
    >
      <Tooltip title={toggleName} placement="bottom">
        <Button
          variant="secondary"
          onClick={onToggleSidebar}
          style={{
            width: controlSize,
            minWidth: controlSize,
            height: controlSize,
            padding: 0,
            borderColor: controlBorder,
            borderRadius: `calc(${tokens.shape.lg} + ${tokens.space.xs})`,
          }}
        >
          <Icon name={compact || sidebarCollapsed ? 'menu' : 'close'} size="small" aria-label={toggleName} />
        </Button>
      </Tooltip>

      <Popover
        trigger="click"
        placement="bottomRight"
        open={accountOpen}
        onOpenChange={setAccountOpen}
        title={username}
        content={(
          <Button variant="text" startIcon="logout" fullWidth onClick={signOut} style={{ color: tokens.colors.status.error }}>
            Logout
          </Button>
        )}
      >
        <Button
          variant="secondary"
          style={{
            height: controlSize,
            padding: '0 12px 0 4px',
            borderColor: controlBorder,
            borderRadius: tokens.shape.full,
            color: tokens.colors.text.primary,
            textTransform: 'none',
          }}
        >
          <span style={{ display: 'flex', alignItems: 'center', gap: 8, minWidth: 0 }}>
            <span aria-hidden style={{ display: 'flex' }}>
              <Avatar
                src={avatar}
                size={32}
                backgroundColor={primaryColor}
                style={{ color: tokens.colors.brand.primaryContrast, fontSize: 14, fontWeight: 700 }}
              >
                {username.charAt(0).toUpperCase()}
              </Avatar>
            </span>
            {!compact && (
              <span
                data-testid="current-user-name"
                style={{ maxWidth: 240, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}
              >
                {username}
              </span>
            )}
            <Icon
              name={accountOpen ? 'expand_less' : 'expand_more'}
              size="small"
              color={tokens.colors.text.secondary}
              aria-label="Open account menu"
            />
          </span>
        </Button>
      </Popover>
    </div>
  );
}

export default AppHeader;
