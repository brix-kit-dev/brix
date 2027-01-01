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
import type { FC } from 'react';
import List from '@mui/material/List';
import ListItem from '@mui/material/ListItem';
import ListItemAvatar from '@mui/material/ListItemAvatar';
import ListItemButton from '@mui/material/ListItemButton';
import ListItemText from '@mui/material/ListItemText';
import ListSubheader from '@mui/material/ListSubheader';
import type { ListItemProps, ListProps } from '@brix-sdk/runtime-sdk-api-web';

export const MuiList: FC<ListProps> = ({ size = 'medium', divider = false, subheader, ...props }) => (
  <List
    {...props}
    dense={size === 'small'}
    subheader={subheader && <ListSubheader>{subheader}</ListSubheader>}
    sx={divider ? { '& > li:not(:last-of-type)': { borderBottom: 1, borderColor: 'divider' } } : undefined}
  />
);

export const MuiListItem: FC<ListItemProps> = ({
  avatar,
  primary,
  secondary,
  secondaryAction,
  selected = false,
  disabled = false,
  divider = false,
  onClick,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const content = (
    <>
      {avatar && <ListItemAvatar>{avatar}</ListItemAvatar>}
      {primary || secondary
        ? <ListItemText primary={primary} secondary={secondary} slotProps={{ secondary: { component: 'div' } }} />
        : children && <ListItemText primary={children} slotProps={{ primary: { component: 'div' } }} />}
    </>
  );
  return (
    <ListItem
      disablePadding={Boolean(onClick)}
      divider={divider}
      secondaryAction={secondaryAction}
      style={style}
      className={className}
      data-testid={testId}
      sx={onClick ? undefined : (theme) => ({
        ...(selected && { backgroundColor: theme.palette.action.selected }),
        ...(disabled && { opacity: theme.palette.action.disabledOpacity }),
      })}
    >
      {onClick ? <ListItemButton selected={selected} disabled={disabled} onClick={onClick}>{content}</ListItemButton> : content}
    </ListItem>
  );
};

export default MuiList;
