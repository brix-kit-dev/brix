/**
 * @file The end of the small window that confirms who is signed in
 * @description The console reads its new session when this window is closed. Nothing is passed to it from here.
 */

import { useEffect } from 'react';
import { useI18n, useUI } from '@brix-sdk/runtime-sdk-react';
import { HOSTED_LOGIN_NAMESPACE } from '../i18n/messages';
import { Frame } from './Frame';

/** @param texts the prefix of the console's own words for it */
export function VerifiedPage({ texts, consoleName }: {
  readonly texts: 'verified' | 'platform.verified';
  readonly consoleName?: string;
}) {
  const { Typography } = useUI();
  const { t } = useI18n(HOSTED_LOGIN_NAMESPACE);
  useEffect(() => {
    // A browser closes only a window that a page has opened; for any other the text below says what to do.
    window.close();
  }, []);
  return (
    <Frame title={t(`${texts}.title`)} consoleName={consoleName}>
      <div role="status">
        <Typography variant="body2">{t(`${texts}.body`)}</Typography>
      </div>
    </Frame>
  );
}
