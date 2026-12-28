/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

/**
 * @file AccountSecurityPage — the console's way to one's own passkeys and recovery codes.
 *
 * The console takes no credentials (super-admin SA-13, root BRX-RS-UI-018), so the menu entry leaves for the
 * hosted page of the identity protocol surface.
 */

import { useEffect } from 'react';
import { PLATFORM_HOSTED_ACCOUNT_PAGE } from '../constants';

export interface AccountSecurityPageProps {
  /** Full-page navigation. By default it takes this page's place, so that "back" returns to the console. */
  readonly leave?: (url: string) => void;
}

function replaceThisPage(url: string): void {
  window.location.replace(url);
}

export function AccountSecurityPage({ leave = replaceThisPage }: AccountSecurityPageProps): JSX.Element {
  useEffect(() => {
    leave(PLATFORM_HOSTED_ACCOUNT_PAGE);
  }, [leave]);
  return <div role="status" style={{ padding: 24 }}>正在打开账号安全…</div>;
}
