/* @vitest-environment jsdom */

import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { AccountSecurityPage } from './AccountSecurityPage';

describe('AccountSecurityPage', () => {
  it('leaves for the hosted page, where passkeys and recovery codes belong, and takes no credential itself', () => {
    const leave = vi.fn();
    render(<AccountSecurityPage leave={leave} />);

    expect(leave).toHaveBeenCalledTimes(1);
    expect(leave).toHaveBeenCalledWith('/auth/platform/account');
    expect(screen.getByRole('status').textContent).toBe('正在打开账号安全…');
    expect(document.querySelector('input')).toBeNull();
  });
});
