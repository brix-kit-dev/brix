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
import ButtonBase from '@mui/material/ButtonBase';
import Step from '@mui/material/Step';
import StepLabel from '@mui/material/StepLabel';
import Stepper from '@mui/material/Stepper';
import Typography from '@mui/material/Typography';
import type { StepsProps } from '@brix-sdk/runtime-sdk-api-web';

/** Steps that lead to one another are buttons in a list. MUI would make them tabs, and there are no panels here. */
export const MuiSteps: FC<StepsProps> = ({
  current = 0,
  items = [],
  direction = 'horizontal',
  size = 'default',
  status = 'process',
  onChange,
  style,
  className,
}) => (
  <Stepper
    activeStep={current}
    orientation={direction}
    alternativeLabel={direction === 'horizontal'}
    style={style}
    className={className}
    sx={size === 'small' ? { '& .MuiStepLabel-label': { fontSize: '0.75rem' }, '& .MuiStepLabel-iconContainer .MuiSvgIcon-root': { fontSize: '1.25rem' } } : undefined}
  >
    {items.map((item, index) => {
      const now = item.status ?? (index === current ? status : index < current ? 'finish' : 'wait');
      const label = (
        <StepLabel
          error={now === 'error'}
          icon={item.icon}
          optional={item.description && <Typography variant="caption" color="text.secondary" component="div">{item.description}</Typography>}
        >
          {item.title}
        </StepLabel>
      );
      return (
        <Step key={index} completed={now === 'finish'} disabled={item.disabled} aria-current={index === current ? 'step' : undefined}>
          {onChange
            ? <ButtonBase disabled={item.disabled} onClick={() => onChange(index)} sx={{ width: '100%', justifyContent: direction === 'horizontal' ? 'center' : 'flex-start' }}>{label}</ButtonBase>
            : label}
        </Step>
      );
    })}
  </Stepper>
);

export default MuiSteps;
