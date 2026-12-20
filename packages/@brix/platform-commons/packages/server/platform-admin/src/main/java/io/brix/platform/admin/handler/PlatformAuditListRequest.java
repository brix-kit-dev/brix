/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * The query of the platform console's audit list. The runtime has checked it against
 * {@code platform-admin/platform-audit-list-request} before the handler runs, so a value it holds is one the schema
 * allows, and one it does not hold was left out (convergence list point 45k-1).
 *
 * @param page the page, from 0; 0 when left out
 * @param size records a page; 20 when left out, and a size above 200 is answered as 200
 * @param sort the order, which is always newest first
 * @param action the action the records name; a blank one filters nothing
 * @param actorIdentityId the identity that acted
 * @param result {@code SUCCESS} or {@code FAILURE}, or both when left out
 * @param fromTime records from this time on, ISO-8601 with an offset
 * @param toTime records before this time, ISO-8601 with an offset
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformAuditListRequest(
        Integer page,
        Integer size,
        String sort,
        String action,
        Long actorIdentityId,
        String result,
        String fromTime,
        String toTime) {
}
