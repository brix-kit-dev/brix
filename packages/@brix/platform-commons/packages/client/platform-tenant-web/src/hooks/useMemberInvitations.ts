/*
 * Copyright 2026 Brix Platform Authors
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

import { useMemo } from 'react';
import { useHttp } from '@brix-sdk/runtime-sdk-react';
import type { HttpCapability } from '@brix-sdk/runtime-sdk-api-web';
import { createMemberInvitationRepository } from '../repositories/MemberInvitationRepository';
import type { InviteeDto, MemberInvitationDto, PageDto } from '../types';
import { useKeyedWrite, type KeyedWrite } from './useKeyedWrite';
import { usePagedList, type PagedList } from './usePagedList';

/** ViewModels of the invitations on the page of the members (multi-tenant §11.3). */

function useInvitationRepository() {
  const http = useHttp();
  return useMemo(() => createMemberInvitationRepository(http as unknown as HttpCapability), [http]);
}

/** Those that are open. Whoever may not invite has none to see, and nothing is asked for. */
export function useMemberInvitations(mayInvite: boolean): PagedList<PageDto<MemberInvitationDto>> {
  const { list } = useInvitationRepository();
  return usePagedList(mayInvite ? list : null);
}

export function useInviteMember(): KeyedWrite<InviteeDto, MemberInvitationDto> {
  return useKeyedWrite(useInvitationRepository().invite);
}

/** Sends the invitation with this id again, or takes it back. */
export function useInvitationChange(change: 'resend' | 'revoke'): KeyedWrite<string, MemberInvitationDto | void> {
  return useKeyedWrite<string, MemberInvitationDto | void>(useInvitationRepository()[change]);
}
