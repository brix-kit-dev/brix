/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { describe, expect, it } from 'vitest';
import { readTime, waited } from './message-time';

describe('readTime', () => {
  it('takes a time as people write it, in the time zone of the browser', () => {
    expect(readTime('2026-12-30 19:26')).toBe(new Date(2026, 11, 30, 19, 26).toISOString());
    expect(readTime(' 2026-1-3T9:05:07 ')).toBe(new Date(2026, 0, 3, 9, 5, 7).toISOString());
    expect(readTime('2026-12-30'), 'a day alone is its beginning').toBe(new Date(2026, 11, 30).toISOString());
  });

  it('refuses what is no time instead of asking for another one', () => {
    for (const text of ['yesterday', '2026-02-30 10:00', '2026-13-01', '2026-12-30 24:01', '2026-12-30 10:60', '30.12.2026']) {
      expect(readTime(text), text).toBeNull();
    }
  });
});

describe('waited', () => {
  it('says how long in the largest unit that fits', () => {
    const text = (from: string) => {
      const [[key], { n }] = waited(from, '2026-12-30T10:00:00Z');
      return `${key} ${n}`;
    };

    expect(text('2026-12-30T09:59:18.4Z')).toBe('messages.seconds 42');
    expect(text('2026-12-30T09:58:01Z')).toBe('messages.minutes 1');
    expect(text('2026-12-30T07:00:00Z')).toBe('messages.hours 3');
    expect(text('2026-12-28T09:00:00Z')).toBe('messages.days 2');
    expect(text('2026-12-30T10:00:05Z'), 'two clocks may differ').toBe('messages.seconds 0');
  });
});
