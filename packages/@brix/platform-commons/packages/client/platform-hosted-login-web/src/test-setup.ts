import { afterEach, expect } from 'vitest';

/** No page shows the picture that the adapter draws for a name it does not know. */
afterEach(() => {
  if (typeof document !== 'undefined') {
    expect(document.querySelector('[data-testid="HelpOutlineOutlinedIcon"]'), 'an icon without a picture').toBeNull();
  }
});
