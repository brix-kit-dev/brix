/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import { failureText } from './failure-text';

const answered = (status: number, response?: unknown) => (
  Object.assign(new Error(`HTTP ${status}`), { name: 'HttpError', status, response }));

describe('failureText', () => {
  it('says what somebody can do about it', () => {
    expect(failureText(answered(401))).toBe('登录已经结束。请刷新页面，重新登录。（HTTP 401）');
    expect(failureText(answered(403, { errorCode: 'endpoint.permission_denied', traceId: 't-1' })))
      .toBe('您没有做这件事的权限。（endpoint.permission_denied，追踪号 t-1）');
    expect(failureText(answered(429))).toBe('请求太多了。请等一分钟再试。（HTTP 429）');
    expect(failureText(answered(500))).toBe('服务器没有做成。请稍后再试。（HTTP 500）');
    expect(failureText(answered(400))).toBe('服务器没有接受这个请求。（HTTP 400）');
  });

  it('has no code to show when nobody answered', () => {
    expect(failureText(answered(0))).toBe('服务器没有回答。请先刷新页面，再试一次。');
    expect(failureText(new TypeError('x is not a function')), 'a fault of the page says nothing to its reader')
      .toBe('服务器没有做成。请稍后再试。');
  });
});
