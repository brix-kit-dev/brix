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
import { useState, type FC, type MouseEvent, type ReactNode } from 'react';
import Breadcrumbs from '@mui/material/Breadcrumbs';
import Link from '@mui/material/Link';
import Menu from '@mui/material/Menu';
import MenuItem from '@mui/material/MenuItem';
import Typography from '@mui/material/Typography';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import NavigateNextIcon from '@mui/icons-material/NavigateNext';
import type { BreadcrumbItem, BreadcrumbProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';

const LINE = { display: 'inline-flex', alignItems: 'center', gap: 0.5 } as const;

/** A page that answers a press itself keeps the browser from loading another one. */
const pressed = (onClick: (() => void) | undefined) => onClick && ((event: MouseEvent) => {
  event.preventDefault();
  onClick();
});

const Crumb: FC<{ item: BreadcrumbItem; current: boolean }> = ({ item, current }) => {
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const face: ReactNode = <>{item.icon && <MuiIcon name={item.icon} size="small" />}{item.label}</>;
  const look = { underline: 'hover', color: current ? 'text.primary' : 'inherit', variant: 'body2', sx: LINE } as const;
  const here = current ? { 'aria-current': 'page' } as const : undefined;

  if (item.menu?.length) {
    return (
      <>
        <Link
          {...look}
          {...here}
          component="button"
          type="button"
          aria-haspopup="menu"
          aria-expanded={anchor !== null}
          onClick={(event: MouseEvent<HTMLElement>) => setAnchor(event.currentTarget)}
        >
          {face}
          <ExpandMoreIcon fontSize="inherit" />
        </Link>
        <Menu anchorEl={anchor} open={anchor !== null} onClose={() => setAnchor(null)}>
          {item.menu.map((entry) => (
            <MenuItem
              key={entry.key}
              {...(entry.href ? { component: 'a', href: entry.href } : undefined)}
              onClick={(event) => {
                setAnchor(null);
                pressed(entry.onClick)?.(event);
              }}
              sx={{ gap: 1 }}
            >
              {entry.icon && <MuiIcon name={entry.icon} size="small" />}
              {entry.label}
            </MenuItem>
          ))}
        </Menu>
      </>
    );
  }
  if (!current && item.href) {
    return <Link {...look} href={item.href} onClick={pressed(item.onClick)}>{face}</Link>;
  }
  if (!current && item.onClick) {
    return <Link {...look} component="button" type="button" onClick={pressed(item.onClick)}>{face}</Link>;
  }
  return (
    <Typography {...here} component="span" variant="body2" color={current ? 'text.primary' : 'text.secondary'} sx={LINE}>
      {face}
    </Typography>
  );
};

export const MuiBreadcrumb: FC<BreadcrumbProps> = ({
  items = [],
  separator = <NavigateNextIcon fontSize="small" />,
  maxItems,
  itemsBeforeCollapse = 1,
  itemsAfterCollapse = 2,
  ...props
}) => (
  <Breadcrumbs
    {...props}
    aria-label="Breadcrumb"
    separator={separator}
    maxItems={maxItems}
    itemsBeforeCollapse={itemsBeforeCollapse}
    itemsAfterCollapse={itemsAfterCollapse}
    sx={{ '& li': { display: 'flex' } }}
  >
    {items.map((item, index) => <Crumb key={item.key ?? index} item={item} current={index === items.length - 1} />)}
  </Breadcrumbs>
);

export default MuiBreadcrumb;
