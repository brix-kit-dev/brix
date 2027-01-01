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
import Box from '@mui/material/Box';
import CircularProgress from '@mui/material/CircularProgress';
import LinearProgress from '@mui/material/LinearProgress';
import Typography from '@mui/material/Typography';
import { keyframes } from '@mui/material/styles';
import type { ComponentSize, ProgressProps, ProgressStatus } from '@brix-sdk/runtime-sdk-api-web';

const COLOR: Record<ProgressStatus, 'primary' | 'success' | 'error'> = {
  normal: 'primary',
  active: 'primary',
  success: 'success',
  error: 'error',
};
const LINE: Record<ComponentSize, number> = { small: 4, medium: 8, large: 12 };
const RING: Record<ComponentSize, { width: number; stroke: number }> = {
  small: { width: 60, stroke: 4 },
  medium: { width: 100, stroke: 6 },
  large: { width: 140, stroke: 8 },
};
/** MUI measures the line of a ring on a circle that is 44 wide. */
const MUI_RING = 44;

const stripes = keyframes({ to: { backgroundPosition: '16px 0' } });
const ACTIVE = {
  backgroundImage: 'linear-gradient(45deg, rgba(255,255,255,.3) 25%, transparent 25% 50%, rgba(255,255,255,.3) 50% 75%, transparent 75%)',
  backgroundSize: '16px 16px',
  animation: `${stripes} 1s linear infinite`,
  '@media (prefers-reduced-motion: reduce)': { animation: 'none' },
};

export const MuiProgress: FC<ProgressProps> = ({
  type = 'line',
  percent = 0,
  status = 'normal',
  showInfo = true,
  size = 'medium',
  width,
  strokeWidth,
  strokeColor,
  trailColor = 'action.selected',
  strokeLinecap = 'round',
  format,
  style,
  className,
  'data-testid': testId,
}) => {
  const value = Math.max(0, Math.min(100, percent));
  const text = format ? format(value) : `${value}%`;
  const told = {
    variant: 'determinate',
    color: COLOR[status === 'normal' && value === 100 ? 'success' : status],
    'aria-label': 'Progress',
    'aria-valuetext': typeof text === 'string' ? text : undefined,
  } as const;
  const around = { style, className, 'data-testid': testId };

  if (type === 'line') {
    const height = strokeWidth ?? LINE[size];
    const borderRadius = strokeLinecap === 'round' ? `${height / 2}px` : 0;
    return (
      <Box {...around} sx={{ display: 'flex', alignItems: 'center', gap: 1, width: '100%' }}>
        <LinearProgress
          {...told}
          value={value}
          sx={{
            flex: 1,
            height,
            borderRadius,
            bgcolor: trailColor,
            '& .MuiLinearProgress-bar': {
              borderRadius,
              ...(strokeColor && {
                background: typeof strokeColor === 'string' ? strokeColor : `linear-gradient(to right, ${strokeColor.from}, ${strokeColor.to})`,
              }),
              ...(status === 'active' && ACTIVE),
            },
          }}
        />
        {showInfo && <Typography variant="body2" color="text.secondary" sx={{ minWidth: 40, textAlign: 'right' }}>{text}</Typography>}
      </Box>
    );
  }

  // A dashboard is a ring that is open at the bottom: three quarters of it, turned.
  const part = type === 'dashboard' ? 0.75 : 1;
  const extent = width ?? RING[size].width;
  const ring = { size: extent, thickness: ((strokeWidth ?? RING[size].stroke) * MUI_RING) / extent };
  const end = { '& circle': { strokeLinecap } };
  return (
    <Box {...around} sx={{ position: 'relative', display: 'inline-grid', placeItems: 'center', '& > *': { gridArea: '1 / 1' } }}>
      <Box sx={{ display: 'grid', '& > *': { gridArea: '1 / 1' }, transform: part < 1 ? 'rotate(-135deg)' : undefined }}>
        <CircularProgress {...ring} variant="determinate" value={100 * part} aria-hidden sx={{ color: trailColor, ...end }} />
        <CircularProgress
          {...told}
          {...ring}
          value={value * part}
          aria-valuenow={value}
          sx={{ ...end, ...(strokeColor && { color: typeof strokeColor === 'string' ? strokeColor : strokeColor.from }) }}
        />
      </Box>
      {showInfo && <Typography variant={size === 'small' ? 'caption' : 'body2'} color="text.secondary">{text}</Typography>}
    </Box>
  );
};

export default MuiProgress;
