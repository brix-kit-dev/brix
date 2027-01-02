/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

const SERVER_FAILED = '服务器没有做成。请稍后再试。';

const BY_STATUS: Readonly<Record<number, string>> = {
  401: '登录已经结束。请刷新页面，重新登录。',
  403: '您没有做这件事的权限。',
  429: '请求太多了。请等一分钟再试。',
};

/** What any page may hear of a change. */
const BY_CODE: Readonly<Record<string, string>> = {
  // The console has asked for it already: this is what the page hears when nobody did.
  'auth.step_up_required': '没有确认是您本人，所以没有做。请再试一次，并在小窗口里确认。如果刚才已经确认过，请告诉运维。',
};

const UNCLEAR = '不知道有没有做成。请再按一次，同样的内容不会做两遍。';

/** The try before is still at it, or somebody else was in the way: the same button is right again. */
const AGAIN: Readonly<Record<string, string>> = {
  'endpoint.idempotency_in_progress': UNCLEAR,
  'persistence.lock_timeout': UNCLEAR,
  'persistence.optimistic_lock_conflict': UNCLEAR,
};

/** The message of an answer that nobody has put into words. */
const BARE_STATUS = /^HTTP \d{3}\b/;

/**
 * What went wrong, for whoever reads the page, in the words of the platform console. The code and the trace number
 * behind it are for the operators, who find the call with them. What the console itself has said of the failure stays:
 * it knows more, such as that the session is another one by now.
 *
 * @param own what this page says of a code that it knows
 * @param unclear what it says of a change when nobody knows whether it has been done: no answer came, or the server
 *                failed and does not say
 */
export function failureText(
  failure: unknown, own: Readonly<Record<string, string>> = {}, unclear?: string,
): string {
  const { name, message = '', status = 0, response } = (failure ?? {}) as {
    name?: string; message?: string; status?: number; response?: unknown;
  };
  if (name !== 'HttpError') {
    return unclear ?? SERVER_FAILED;
  }
  if (status === 0) {
    return unclear ?? '服务器没有回答。请先刷新页面，再试一次。';
  }
  const { errorCode, traceId } = (response ?? {}) as { errorCode?: string; traceId?: string };
  const failed = status >= 500;
  const known = errorCode === undefined ? undefined : own[errorCode] ?? BY_CODE[errorCode];
  if (known && !failed) {
    return known;
  }
  const words = known ?? (failed ? unclear : undefined)
    ?? (BARE_STATUS.test(message) ? BY_STATUS[status] ?? (failed ? SERVER_FAILED : '服务器没有接受这个请求。') : message);
  return `${words}（${errorCode ?? `HTTP ${status}`}${traceId ? `，追踪号 ${traceId}` : ''}）`;
}

/**
 * Why a dialog has not made its change, which has a key of its own; `null` when nothing has failed.
 *
 * @param own what the dialog says of a code that it knows
 */
export function refusalText(failure: unknown, own: Readonly<Record<string, string>>): string | null {
  return failure === null ? null : failureText(failure, { ...AGAIN, ...own }, UNCLEAR);
}
