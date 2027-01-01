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
import { useId, useState, type FC, type MouseEvent } from 'react';
import Box from '@mui/material/Box';
import ClickAwayListener from '@mui/material/ClickAwayListener';
import Popover from '@mui/material/Popover';
import Tooltip from '@mui/material/Tooltip';
import Typography from '@mui/material/Typography';
import type { PopoverProps, PopoverTrigger } from '@brix-sdk/runtime-sdk-api-web';
import { OverlayTarget } from '../internal/OverlayTarget';
import { origins, PLACEMENTS } from '../internal/placement';

/**
 * One that opens by a press takes the focus and gives it back, as a small dialog. One that opens at the mouse or at the
 * focus only describes its element and leaves the focus there. A press opens it as well: a finger has no other way.
 */
export const MuiPopover: FC<PopoverProps> = ({
  title,
  content,
  open: givenOpen,
  defaultOpen = false,
  placement = 'top',
  trigger = 'hover',
  arrow = true,
  mouseEnterDelay = 100,
  mouseLeaveDelay = 100,
  overlayStyle,
  overlayClassName,
  zIndex,
  onOpenChange,
  className,
  style,
  'data-testid': testId,
  children,
}) => {
  const [ownOpen, setOwnOpen] = useState(defaultOpen);
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const titleId = useId();
  const open = givenOpen ?? ownOpen;

  const change = (next: boolean): void => {
    if (next !== open) {
      setOwnOpen(next);
      onOpenChange?.(next);
    }
  };
  const opensAt = (one: PopoverTrigger): boolean => (Array.isArray(trigger) ? trigger.includes(one) : trigger === one);
  const presses = {
    onClick: opensAt('click') ? () => change(true) : undefined,
    onContextMenu: opensAt('contextMenu') ? (event: MouseEvent) => {
      event.preventDefault();
      change(true);
    } : undefined,
  };
  const card = (
    <Box className={className} style={style} data-testid={testId}>
      {title && (
        <Typography id={titleId} variant="subtitle2" component="div" sx={{ px: 2, pt: 1.5, pb: content ? 0 : 1.5 }}>
          {title}
        </Typography>
      )}
      {content && <Box sx={{ px: 2, py: 1.5, typography: 'body2' }}>{content}</Box>}
    </Box>
  );

  if (opensAt('hover') || opensAt('focus')) {
    return (
      <ClickAwayListener onClickAway={() => change(false)}>
        <span style={{ display: 'inline-flex', maxWidth: '100%' }}>
          <Tooltip
            describeChild
            title={card}
            open={open}
            onOpen={() => change(true)}
            onClose={() => change(false)}
            placement={PLACEMENTS[placement]}
            arrow={arrow}
            enterDelay={mouseEnterDelay}
            leaveDelay={mouseLeaveDelay}
            disableHoverListener={!opensAt('hover')}
            disableTouchListener
            disableFocusListener={!opensAt('focus')}
            slotProps={{
              popper: { sx: { zIndex } },
              tooltip: {
                className: overlayClassName,
                style: overlayStyle,
                sx: { p: 0, maxWidth: 350, bgcolor: 'background.paper', color: 'text.primary', boxShadow: 8 },
              },
              arrow: { sx: { color: 'background.paper' } },
            }}
          >
            <OverlayTarget {...presses} onClick={() => change(true)}>{children}</OverlayTarget>
          </Tooltip>
        </span>
      </ClickAwayListener>
    );
  }

  return (
    <>
      <OverlayTarget ref={setAnchor} aria-haspopup="dialog" aria-expanded={open} {...presses}>{children}</OverlayTarget>
      <Popover
        open={open && anchor !== null}
        anchorEl={anchor}
        onClose={() => change(false)}
        {...origins(placement)}
        sx={{ zIndex }}
        slotProps={{
          paper: {
            ...(title ? { role: 'dialog', 'aria-labelledby': titleId } : undefined),
            className: overlayClassName,
            style: overlayStyle,
            sx: { minWidth: 180, maxWidth: 'min(350px, calc(100% - 32px))' },
          },
        }}
      >
        {card}
      </Popover>
    </>
  );
};

export default MuiPopover;
