/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

/**
 * Request for ending another administrator's access to the platform.
 *
 * @param id their platform grant, from the path
 * @param reason why
 * @since 3.4.0
 */
public record RevokePlatformAdminRequest(
        Long id,
        String reason
) {}
