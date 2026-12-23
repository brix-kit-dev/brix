package io.brix.platform.admin.dto;

public record PlatformTotpLoginRequest(
        String mfaChallengeToken,
        String totpCode
) {}