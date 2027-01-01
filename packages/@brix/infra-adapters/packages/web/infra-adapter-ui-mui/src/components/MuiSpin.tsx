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
import { useEffect, useId, useState, type FC } from 'react';
import Backdrop from '@mui/material/Backdrop';
import Box from '@mui/material/Box';
import CircularProgress from '@mui/material/CircularProgress';
import Typography from '@mui/material/Typography';
import type { ComponentSize, SpinProps } from '@brix-sdk/runtime-sdk-api-web';

const SIZE: Record<ComponentSize, number> = { small: 20, medium: 32, large: 44 };
const DIRECTION = { top: 'column-reverse', bottom: 'column', left: 'row-reverse', right: 'row' } as const;

export const MuiSpin: FC<SpinProps> = ({
  spinning = true,
  size = 'medium',
  tip,
  tipAlign = 'bottom',
  delay = 0,
  indicator,
  fullScreen = false,
  style,
  wrapperStyle,
  className,
  'data-testid': testId,
  children,
}) => {
  const tipId = useId();
  const [waited, setWaited] = useState(!delay);
  const shown = spinning && waited;

  useEffect(() => {
    if (!spinning || !delay) {
      setWaited(!delay);
      return undefined;
    }
    const timer = setTimeout(() => setWaited(true), delay);
    return () => clearTimeout(timer);
  }, [spinning, delay]);

  const spinner = (
    <Box sx={{ display: 'flex', flexDirection: DIRECTION[tipAlign], alignItems: 'center', justifyContent: 'center', gap: 1 }}>
      {indicator ?? <CircularProgress size={SIZE[size]} color={fullScreen ? 'inherit' : 'primary'} {...(tip ? { 'aria-labelledby': tipId } : { 'aria-label': 'Loading' })} />}
      {tip && <Typography id={tipId} variant="body2" color={fullScreen ? 'inherit' : 'text.secondary'} component="div" sx={{ textAlign: 'center' }}>{tip}</Typography>}
    </Box>
  );

  if (fullScreen) {
    return (
      <Backdrop open={shown} unmountOnExit style={style} className={className} data-testid={testId} sx={{ color: 'common.white', zIndex: (theme) => theme.zIndex.modal + 1 }}>
        {spinner}
      </Backdrop>
    );
  }
  if (!children) {
    return shown ? <Box style={style} className={className} data-testid={testId} sx={{ display: 'inline-flex' }}>{spinner}</Box> : null;
  }
  return (
    <Box style={wrapperStyle} data-testid={testId} aria-busy={shown || undefined} sx={{ position: 'relative' }}>
      <Box sx={{ transition: 'opacity 0.3s', ...(shown && { opacity: 0.5, pointerEvents: 'none' }) }}>{children}</Box>
      {shown && (
        <Box style={style} className={className} sx={{ position: 'absolute', inset: 0, zIndex: 1, display: 'grid', placeItems: 'center' }}>{spinner}</Box>
      )}
    </Box>
  );
};

export default MuiSpin;
