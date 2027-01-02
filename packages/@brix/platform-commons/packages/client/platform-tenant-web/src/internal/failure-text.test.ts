/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import { failureText } from './failure-text';

const answered = (status: number, response?: unknown, message = `HTTP ${status}`) => (
  Object.assign(new Error(message), { name: 'HttpError', status, response }));

describe('failureText', () => {
  it('says what somebody can do about it', () => {
    expect(failureText(answered(401))).toBe('登录已经结束。请刷新页面，重新登录。（HTTP 401）');
    expect(failureText(answered(403, { errorCode: 'endpoint.permission_denied', traceId: 't-1' })))
      .toBe('您没有做这件事的权限。（endpoint.permission_denied，追踪号 t-1）');
    expect(failureText(answered(429))).toBe('请求太多了。请等一分钟再试。（HTTP 429）');
    expect(failureText(answered(500))).toBe('服务器没有做成。请稍后再试。（HTTP 500）');
    expect(failureText(answered(400))).toBe('服务器没有接受这个请求。（HTTP 400）');
  });

  it('says that somebody has not confirmed who they are, not that they are signed out', () => {
    expect(failureText(answered(401, { errorCode: 'auth.step_up_required', traceId: 't-1' }), {}, '不知道。'))
      .toBe('没有确认是您本人，所以没有做。请再试一次，并在小窗口里确认。如果刚才已经确认过，请告诉运维。');
  });

  it('leaves the words of the console as they are, which knows more', () => {
    expect(failureText(answered(403, { errorCode: 'BFF_CSRF_REJECTED' }, '登录已经换过，这次的改动没有保存。请刷新页面再试。')))
      .toBe('登录已经换过，这次的改动没有保存。请刷新页面再试。（BFF_CSRF_REJECTED）');
  });

  it('takes the words of the page for the codes that it knows', () => {
    const own = { taken: '已经有了。', broken: '寄不出去。' };

    expect(failureText(answered(409, { errorCode: 'taken', traceId: 't-1' }), own)).toBe('已经有了。');
    expect(failureText(answered(503, { errorCode: 'broken', traceId: 't-1' }), own, '不知道。'), 'the operators look for it')
      .toBe('寄不出去。（broken，追踪号 t-1）');
  });

  it('says of a change that nobody knows, when nobody does', () => {
    expect(failureText(answered(0), {}, '不知道。')).toBe('不知道。');
    expect(failureText(answered(500, { errorCode: 'x' }, '暂时不可用，请稍后再试。'), {}, '不知道。')).toBe('不知道。（x）');
    expect(failureText(new TypeError('x is not a function'), {}, '不知道。')).toBe('不知道。');
    expect(failureText(answered(400), {}, '不知道。')).toBe('服务器没有接受这个请求。（HTTP 400）');
  });

  it('has no code to show when nobody answered', () => {
    expect(failureText(answered(0))).toBe('服务器没有回答。请先刷新页面，再试一次。');
    expect(failureText(new TypeError('x is not a function')), 'a fault of the page says nothing to its reader')
      .toBe('服务器没有做成。请稍后再试。');
  });
});
