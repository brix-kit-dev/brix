/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * The query of the platform administrator list. The runtime has checked it against
 * {@code platform-admin/platform-admin-list-request/1.0.0} before the handler runs, so a value it holds is one the
 * schema allows, and one it does not hold was left out (standard-link queue item 39, 39i, D271).
 *
 * @param page the page, from 0; 0 when left out
 * @param size rows a page; 20 when left out, and a size above 200 is answered as 200
 * @param sort a field, then its direction; a field alone sorts descending, and createdAt descending when left out
 * @param status the administrators' status, or all when left out
 * @param q text the email or the username contains, in any case; a blank one filters nothing
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformAdminListRequest(Integer page, Integer size, String sort, String status, String q) {
}
