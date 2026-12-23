package io.brix.platform.admin.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PlatformSetupCompleteRequest(
        @JsonProperty("token")
        String setupToken,
        String challengeId,
        String password,
        String totpCode
) {}
