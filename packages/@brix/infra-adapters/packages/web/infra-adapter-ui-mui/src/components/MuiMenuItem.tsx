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
import type { FC, ReactNode } from 'react';
import Chip from '@mui/material/Chip';
import ListItem from '@mui/material/ListItem';
import ListItemButton from '@mui/material/ListItemButton';
import ListItemIcon from '@mui/material/ListItemIcon';
import ListItemText from '@mui/material/ListItemText';
import Tooltip from '@mui/material/Tooltip';
import ExpandLessIcon from '@mui/icons-material/ExpandLess';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import type { MenuItemProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';
import { visuallyHidden } from '../internal/visuallyHidden';
import { MuiBadge } from './MuiBadge';

interface EntryProps extends MenuItemProps {
  /** Given for a group only: whether the entries inside show. */
  readonly expanded?: boolean;
  /** The entries of the group. */
  readonly children?: ReactNode;
}

/** An entry of a menu, which is an item of a list: a screen reader says how many there are, and where the user is. */
export const MuiMenuItem: FC<EntryProps> = ({
  item,
  selected = false,
  depth = 0,
  collapsed = false,
  onClick,
  expanded,
  style,
  className,
  children,
}) => {
  if (item.hidden) {
    return null;
  }
  const initial = typeof item.label === 'string' ? item.label.slice(0, 1) : '•';
  const icon = item.icon ? <MuiIcon name={item.icon} size="small" /> : collapsed && <span aria-hidden>{initial}</span>;

  const button = (
    <ListItemButton
      selected={selected}
      disabled={item.disabled}
      onClick={onClick}
      aria-current={selected ? 'page' : undefined}
      aria-expanded={expanded}
      style={style}
      className={className}
      // Higher where a finger presses it.
      sx={{ minHeight: { xs: 48, sm: 40 }, py: 0.5, pl: collapsed ? 2 : 2 + depth * 2, justifyContent: collapsed ? 'center' : undefined }}
    >
      {icon && <ListItemIcon sx={{ minWidth: collapsed ? 0 : 36 }}>{collapsed && item.badge ? <MuiBadge count={item.badge} color="error">{icon}</MuiBadge> : icon}</ListItemIcon>}
      {collapsed
        ? <span style={visuallyHidden}>{item.label}</span>
        : <ListItemText primary={item.label} slotProps={{ primary: { noWrap: true, sx: { fontWeight: selected ? 600 : 400 } } }} />}
      {!collapsed && Boolean(item.badge) && <Chip size="small" color="error" label={item.badge} sx={{ ml: 1 }} />}
      {!collapsed && expanded !== undefined && (expanded ? <ExpandLessIcon /> : <ExpandMoreIcon />)}
    </ListItemButton>
  );

  return (
    <ListItem disablePadding sx={{ display: 'block' }}>
      {collapsed ? <Tooltip title={item.label} placement="right">{button}</Tooltip> : button}
      {children}
    </ListItem>
  );
};

export default MuiMenuItem;
