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
import { useId, useState, type FC, type ReactNode } from 'react';
import Accordion from '@mui/material/Accordion';
import AccordionDetails from '@mui/material/AccordionDetails';
import AccordionSummary from '@mui/material/AccordionSummary';
import Box from '@mui/material/Box';
import ExpandMoreIcon from '@mui/icons-material/ExpandMore';
import type { CollapseItem, CollapsePanelProps, CollapseProps, ComponentSize } from '@brix-sdk/runtime-sdk-api-web';
import { entriesOf, useOpened } from '../internal/panels';

type Panel = CollapseItem & Pick<CollapsePanelProps, 'style' | 'headerStyle' | 'className'>;

const PADDING: Record<ComponentSize, number> = { small: 1, medium: 1.5, large: 2 };

interface HeaderProps {
  readonly id: string;
  readonly 'aria-controls': string;
  readonly panel: Panel;
  readonly size: ComponentSize;
  readonly iconFirst: boolean;
  /** Only the icon opens the panel, not the label beside it. */
  readonly iconOnly: boolean;
}

/** MUI reads the two ids from its first child. What the page adds stands beside the button, not inside. */
const Header: FC<HeaderProps> = ({ id, 'aria-controls': controls, panel, size, iconFirst, iconOnly }) => {
  const label: ReactNode = <Box component="span" id={`${id}-label`} sx={{ flex: 1, fontWeight: 500 }}>{panel.label}</Box>;
  return (
    <Box
      style={panel.headerStyle}
      sx={{ display: 'flex', alignItems: 'center', gap: 1, pr: panel.extra ? 2 : 0, flexDirection: iconFirst || !iconOnly ? 'row' : 'row-reverse' }}
    >
      <AccordionSummary
        id={id}
        aria-controls={controls}
        aria-labelledby={`${id}-label`}
        expandIcon={panel.showArrow === false && !iconOnly ? undefined : <ExpandMoreIcon />}
        sx={{
          flex: iconOnly ? 'none' : 1,
          minHeight: 48,
          px: PADDING[size],
          gap: 1,
          flexDirection: iconFirst ? 'row-reverse' : 'row',
        }}
      >
        {!iconOnly && label}
      </AccordionSummary>
      {iconOnly && label}
      {panel.extra && <Box sx={{ flex: 'none' }}>{panel.extra}</Box>}
    </Box>
  );
};

export const MuiCollapse: FC<CollapseProps> = ({
  activeKey,
  defaultActiveKey = [],
  items = [],
  accordion = false,
  bordered = true,
  ghost = false,
  size = 'medium',
  expandIconPosition = 'start',
  collapsible = 'header',
  destroyInactivePanel = false,
  onChange,
  style,
  className,
  'data-testid': testId,
  children,
}) => {
  const id = useId();
  const [ownKeys, setOwnKeys] = useState(defaultActiveKey);
  const active = [activeKey ?? ownKeys].flat().filter(Boolean);
  const opened = useOpened(active);
  const panels: Panel[] = [
    ...items,
    ...entriesOf<CollapsePanelProps>(children).map(({ header, ...panel }) => ({ ...panel, label: header })),
  ];

  const change = (key: string, open: boolean): void => {
    const others = accordion ? [] : active.filter((one) => one !== key);
    const next = open ? [...others, key] : others;
    setOwnKeys(next);
    onChange?.(accordion ? next[0] ?? '' : next);
  };

  return (
    <Box
      style={style}
      className={className}
      data-testid={testId}
      sx={bordered && !ghost ? { border: 1, borderColor: 'divider', borderRadius: 1, overflow: 'hidden' } : undefined}
    >
      {panels.map((panel) => {
        const how = panel.collapsible ?? collapsible;
        const gone = destroyInactivePanel && !panel.forceRender;
        return (
          <Accordion
            key={panel.key}
            expanded={active.includes(panel.key)}
            disabled={panel.disabled || how === 'disabled'}
            onChange={(_event, open) => change(panel.key, open)}
            disableGutters
            elevation={0}
            square
            style={panel.style}
            className={panel.className}
            sx={ghost ? { bgcolor: 'transparent', '&::before': { display: 'none' } } : undefined}
            slotProps={{ heading: { component: 'div' }, transition: { unmountOnExit: gone } }}
          >
            <Header
              id={`${id}-${panel.key}`}
              aria-controls={`${id}-${panel.key}-panel`}
              panel={panel}
              size={size}
              iconFirst={expandIconPosition === 'start'}
              iconOnly={how === 'icon'}
            />
            <AccordionDetails sx={{ p: PADDING[size] }}>
              {(panel.forceRender || opened.has(panel.key)) && panel.children}
            </AccordionDetails>
          </Accordion>
        );
      })}
    </Box>
  );
};

/** A way to write a panel as a component: the Collapse around it reads its props and draws it. */
export const MuiCollapsePanel: FC<CollapsePanelProps> = ({ children }) => <>{children}</>;

export default MuiCollapse;
