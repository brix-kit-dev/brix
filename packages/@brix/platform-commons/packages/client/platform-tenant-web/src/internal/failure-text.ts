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

/**
 * What went wrong, for whoever reads the page, in the words of the platform console. The code and the trace number
 * behind it are for the operators, who find the call with them.
 */
export function failureText(failure: unknown): string {
  const { name, status = 0, response } = (failure ?? {}) as { name?: string; status?: number; response?: unknown };
  if (name !== 'HttpError') {
    return SERVER_FAILED;
  }
  if (status === 0) {
    return '服务器没有回答。请先刷新页面，再试一次。';
  }
  const { errorCode, traceId } = (response ?? {}) as { errorCode?: string; traceId?: string };
  const words = BY_STATUS[status] ?? (status >= 500 ? SERVER_FAILED : '服务器没有接受这个请求。');
  return `${words}（${errorCode ?? `HTTP ${status}`}${traceId ? `，追踪号 ${traceId}` : ''}）`;
}
