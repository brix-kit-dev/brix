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
import { useId, useState, type FC, type KeyboardEvent, type ReactNode } from 'react';
import Box from '@mui/material/Box';
import IconButton from '@mui/material/IconButton';
import Tab from '@mui/material/Tab';
import Tabs from '@mui/material/Tabs';
import AddIcon from '@mui/icons-material/Add';
import CloseIcon from '@mui/icons-material/Close';
import type { ComponentSize, TabItem, TabPaneProps, TabPosition, TabsProps } from '@brix-sdk/runtime-sdk-api-web';
import { MuiIcon } from '../icons/MuiIcon';
import { entriesOf, useOpened } from '../internal/panels';

type Entry = TabItem & Pick<TabPaneProps, 'style' | 'className'>;

const HEIGHT: Record<ComponentSize, number> = { small: 36, medium: 48, large: 56 };
const DIRECTION = { top: 'column', bottom: 'column-reverse', left: 'row', right: 'row-reverse' } as const;
/** The side of the bar where its line to the panel is. */
const LINE: Record<TabPosition, string> = { top: 'borderBottom', bottom: 'borderTop', left: 'borderRight', right: 'borderLeft' };
const CARD = {
  '& .MuiTabs-indicator': { display: 'none' },
  '& .MuiTab-root': { border: 1, borderColor: 'divider', borderBottom: 0, borderRadius: '8px 8px 0 0', mr: '2px' },
  '& .MuiTab-root.Mui-selected': { bgcolor: 'background.paper' },
};

function sides(content: TabsProps['tabBarExtraContent']): { left?: ReactNode; right?: ReactNode } {
  return content && typeof content === 'object' && ('left' in content || 'right' in content) ? content : { right: content as ReactNode };
}

/** MUI gives everything in its bar the properties of a tab, which a button does not take. */
const CloseTab: FC<{ value: string; label: string; onPress(): void }> = ({ label, onPress }) => (
  <IconButton size="small" aria-label={label} onClick={onPress} sx={{ alignSelf: 'center', zIndex: 1, width: 24, height: 24, ml: '-32px', mr: 1 }}>
    <CloseIcon sx={{ fontSize: 16 }} />
  </IconButton>
);

export const MuiTabs: FC<TabsProps> = ({
  activeKey,
  defaultActiveKey,
  items = [],
  type = 'line',
  tabPosition = 'top',
  size = 'medium',
  centered = false,
  destroyInactiveTabPane = false,
  tabBarExtraContent,
  tabBarGutter,
  onChange,
  onEdit,
  onTabClick,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const id = useId();
  const [ownKey, setOwnKey] = useState(defaultActiveKey);
  const entries: Entry[] = [
    ...items,
    ...entriesOf<TabPaneProps>(children).map(({ tab, ...pane }) => ({ ...pane, label: tab })),
  ];
  const has = (key: string | undefined): boolean => entries.some((entry) => entry.key === key);
  // Without a word from the page another tab opens when the one that was open is closed.
  const wanted = activeKey ?? (has(ownKey) ? ownKey : entries.find((entry) => !entry.disabled)?.key);
  const active = has(wanted) ? wanted : undefined;
  const opened = useOpened(active === undefined ? [] : [active]);

  const vertical = tabPosition === 'left' || tabPosition === 'right';
  const extra = sides(tabBarExtraContent);
  const hasPanels = entries.some((entry) => entry.children !== undefined && entry.children !== null);
  const draws = (entry: Entry): boolean => hasPanels && (entry.key === active || Boolean(entry.forceRender) || (!destroyInactiveTabPane && opened.has(entry.key)));
  const canClose = (entry: Entry): boolean => type === 'editable-card' && entry.closable !== false && !entry.disabled;

  return (
    <Box style={style} className={className} data-testid={testId} sx={{ display: 'flex', flexDirection: DIRECTION[tabPosition], minWidth: 0 }}>
      <Box sx={{ display: 'flex', flexDirection: vertical ? 'column' : 'row', alignItems: 'center', minWidth: 0, [LINE[tabPosition]]: 1, borderColor: 'divider' }}>
        {extra.left && <Box sx={{ px: 1 }}>{extra.left}</Box>}
        <Tabs
          value={active ?? false}
          onChange={(_event, key: string) => {
            setOwnKey(key);
            onChange?.(key);
          }}
          orientation={vertical ? 'vertical' : 'horizontal'}
          variant={centered ? 'standard' : 'scrollable'}
          centered={centered && !vertical}
          sx={{
            flex: 1,
            minWidth: 0,
            minHeight: HEIGHT[size],
            ...(type !== 'line' && CARD),
            '& .MuiTab-root + .MuiTab-root': { ml: tabBarGutter === undefined ? undefined : `${tabBarGutter}px` },
          }}
        >
          {entries.flatMap((entry) => [
            <Tab
              key={entry.key}
              value={entry.key}
              label={entry.label}
              icon={entry.icon ? <MuiIcon name={entry.icon} size="small" /> : undefined}
              iconPosition="start"
              disabled={entry.disabled}
              id={`${id}-${entry.key}`}
              aria-controls={draws(entry) ? `${id}-${entry.key}-panel` : undefined}
              onClick={() => onTabClick?.(entry.key)}
              onKeyDown={canClose(entry) ? (event: KeyboardEvent) => event.key === 'Delete' && onEdit?.(entry.key, 'remove') : undefined}
              sx={{ minHeight: HEIGHT[size], textTransform: 'none', pr: canClose(entry) ? 5 : undefined }}
            />,
            ...(canClose(entry) ? [(
              <CloseTab
                key={`close ${entry.key}`}
                value={`close ${entry.key}`}
                label={typeof entry.label === 'string' ? `Close ${entry.label}` : 'Close'}
                onPress={() => onEdit?.(entry.key, 'remove')}
              />
            )] : []),
          ])}
        </Tabs>
        {type === 'editable-card' && <IconButton size="small" aria-label="Add" onClick={() => onEdit?.('', 'add')} sx={{ mx: 1 }}><AddIcon /></IconButton>}
        {extra.right && <Box sx={{ px: 1 }}>{extra.right}</Box>}
      </Box>
      {entries.filter(draws).map((entry) => (
        <Box
          key={entry.key}
          role="tabpanel"
          id={`${id}-${entry.key}-panel`}
          aria-labelledby={`${id}-${entry.key}`}
          hidden={entry.key !== active}
          style={entry.style}
          className={entry.className}
          sx={{ flex: 1, minWidth: 0, p: 2 }}
        >
          {entry.children}
        </Box>
      ))}
    </Box>
  );
};

/** A way to write a tab as a component: the Tabs around it read its props and draw it. */
export const MuiTabPane: FC<TabPaneProps> = ({ children }) => <>{children}</>;

export default MuiTabs;
