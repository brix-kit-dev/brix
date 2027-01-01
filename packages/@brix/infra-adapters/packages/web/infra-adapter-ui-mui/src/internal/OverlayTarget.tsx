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
import { forwardRef, useEffect, useRef, type HTMLAttributes } from 'react';
import { useForkRef } from '@mui/material/utils';

const CONTROL = 'button, a[href], input, select, textarea, [tabindex]';

/**
 * What a tooltip or a popover hangs on. It takes the handlers and the ref, which the page's own element may not take,
 * and gives the ARIA attributes to the control inside, where a screen reader looks for them.
 */
export const OverlayTarget = forwardRef<HTMLSpanElement, HTMLAttributes<HTMLSpanElement>>(function OverlayTarget(
  { title: _browserTooltip, 'aria-describedby': describedBy, 'aria-haspopup': popup, 'aria-expanded': expanded, ...props },
  ref,
) {
  const own = useRef<HTMLSpanElement>(null);

  useEffect(() => {
    const control = own.current?.querySelector(CONTROL) ?? own.current;
    const before = control?.getAttribute('aria-describedby');
    if (!control || !describedBy) {
      return undefined;
    }
    control.setAttribute('aria-describedby', before ? `${before} ${describedBy}` : describedBy);
    return () => {
      if (before) {
        control.setAttribute('aria-describedby', before);
      } else {
        control.removeAttribute('aria-describedby');
      }
    };
  }, [describedBy]);

  useEffect(() => {
    const control = own.current?.querySelector(CONTROL);
    if (control && popup !== undefined) {
      control.setAttribute('aria-haspopup', String(popup));
      control.setAttribute('aria-expanded', String(expanded ?? false));
    }
  }, [popup, expanded]);

  return <span {...props} ref={useForkRef(own, ref)} style={{ display: 'inline-flex', maxWidth: '100%' }} />;
});
