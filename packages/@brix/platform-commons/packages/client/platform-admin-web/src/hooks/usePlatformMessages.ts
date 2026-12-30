/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { usePageState } from '@brix-sdk/runtime-sdk-react';
import { useRepositories } from './useRepositories';
import type {
  PlatformMessageOverviewDto,
  PlatformMessagePayloadDto,
  PlatformMessageQuery,
  PlatformMessageWayDto,
} from '../types';

export interface UsePlatformMessagesResult {
  data: PlatformMessageOverviewDto | null;
  loading: boolean;
  error: Error | null;
  /** What the page shown was asked with. */
  query: PlatformMessageQuery;
  /** Looks once more, with this query. */
  search: (query: PlatformMessageQuery) => void;
  /** Goes on to the messages before those shown. */
  older: () => void;
  refresh: () => Promise<void>;
}

/** The message page. The backend records each look, so nothing here looks by itself, and none counts twice. */
export function usePlatformMessages(): UsePlatformMessagesResult {
  const { message } = useRepositories();
  const { data, isLoading, error, run } = usePageState<PlatformMessageOverviewDto>();
  const [query, setQuery] = useState<PlatformMessageQuery>({});

  const load = useCallback(async (): Promise<void> => {
    await run(() => message.overview(query));
  }, [message, query, run]);
  useOnceFor(query, load);

  const search = useCallback((next: PlatformMessageQuery) => {
    const { olderThan, ...filters } = next;
    setQuery(olderThan === undefined ? filters : next);
  }, []);
  const older = useCallback(() => {
    if (data?.older) {
      setQuery({ ...query, olderThan: data.older });
    }
  }, [data, query]);

  return { data, loading: isLoading, error, query, search, older, refresh: load };
}

export interface UsePlatformMessageResult {
  way: PlatformMessageWayDto | null;
  loading: boolean;
  error: Error | null;
  /** What it says, once somebody has asked to see it. */
  payload: PlatformMessagePayloadDto | null;
  payloadLoading: boolean;
  payloadError: Error | null;
  showPayload: () => Promise<void>;
}

/** One message; what it says is asked for by itself, since that is a look of its own with a permission of its own. */
export function usePlatformMessage(messageId: string): UsePlatformMessageResult {
  const { message } = useRepositories();
  const way = usePageState<PlatformMessageWayDto>();
  const payload = usePageState<PlatformMessagePayloadDto>();
  const { run: runWay } = way;
  const { run: runPayload } = payload;

  const follow = useCallback(async (): Promise<void> => {
    await runWay(() => message.way(messageId));
  }, [message, messageId, runWay]);
  useOnceFor(messageId, follow);

  const showPayload = useCallback(async (): Promise<void> => {
    await runPayload(() => message.payload(messageId));
  }, [message, messageId, runPayload]);

  return {
    way: way.data,
    loading: way.isLoading,
    error: way.error,
    payload: payload.data,
    payloadLoading: payload.isLoading,
    payloadError: payload.error,
    showPayload,
  };
}

/** Looks when what is asked for has changed, and once: React's strict mode runs an effect twice when a page opens. */
function useOnceFor(asked: unknown, look: () => Promise<void>): void {
  const looked = useRef<unknown>(undefined);
  useEffect(() => {
    if (looked.current !== asked) {
      looked.current = asked;
      void look();
    }
  }, [asked, look]);
}
