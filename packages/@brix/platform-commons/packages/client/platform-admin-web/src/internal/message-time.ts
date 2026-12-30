/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { I18N_KEYS, type I18nTuple } from '../i18n';

const TEXTS = I18N_KEYS.messages;
const TIME = /^(\d{4})-(\d{1,2})-(\d{1,2})(?:[ T](\d{1,2}):(\d{2})(?::(\d{2}))?)?$/;

/**
 * Reads a time as people write it, such as `2026-12-30 19:26`, in this browser's time zone; a day alone is its beginning.
 *
 * @returns the time as the server takes it, or `null` when it is none
 */
export function readTime(text: string): string | null {
  const parts = TIME.exec(text.trim());
  if (!parts) {
    return null;
  }
  const [year, month, day, hour, minute, second] = parts.slice(1).map((part) => Number(part ?? 0));
  const time = new Date(year, month - 1, day, hour, minute, second);
  // The 31st of a shorter month would be a day of the next one.
  const meant = time.getMonth() === month - 1 && time.getDate() === day && time.getHours() === hour
    && time.getMinutes() === minute && time.getSeconds() === second;
  return meant ? time.toISOString() : null;
}

export function showTime(time: string): string {
  return new Date(time).toLocaleString();
}

/** How long something has waited, in the largest unit that fits. */
export function waited(from: string, until: string): [I18nTuple, { n: number }] {
  const seconds = Math.max(0, Math.round((Date.parse(until) - Date.parse(from)) / 1000));
  if (seconds < 60) {
    return [TEXTS.seconds, { n: seconds }];
  }
  if (seconds < 3600) {
    return [TEXTS.minutes, { n: Math.floor(seconds / 60) }];
  }
  return seconds < 86400
    ? [TEXTS.hours, { n: Math.floor(seconds / 3600) }]
    : [TEXTS.days, { n: Math.floor(seconds / 86400) }];
}
