package io.brix.platform.admin.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PlatformSetupTotpInitRequest(
        @JsonProperty("token")
        String setupToken
) {}
