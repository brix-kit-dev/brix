package io.brix.platform.admin.dto;

import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class PlatformAdminResponseDtoTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

    @Test
    void createPlatformAdminResponseContainsOnlyIdsAndSetupLinkStatus() throws Exception {
        CreatePlatformAdminResponse response = new CreatePlatformAdminResponse(
                976369206184382464L,
                974180454301175808L,
                true);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertEquals("976369206184382464", json.get("id").asString());
        assertEquals("974180454301175808", json.get("identityId").asString());
        assertTrue(json.get("setupLinkSent").asBoolean());
        assertFalse(json.get("id").isNumber());
        assertFalse(json.has("password"));
        assertFalse(json.has("setupUrl"));
        assertFalse(json.has("setupToken"));
    }

    @Test
    void platformAdminDtoSerializesSnowflakeIdsAsStrings() throws Exception {
        PlatformAdminDto response = new PlatformAdminDto(
                976369206184382464L,
                974180454301175808L,
                "platform-super-admin",
                "super-admin@example.invalid",
                "PLATFORM_SUPER_ADMIN",
                "ACTIVE",
                false,
                null,
                OffsetDateTime.parse("2026-05-18T12:00:00Z"),
                "PENDING_SETUP",
                null);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(response));

        assertEquals("976369206184382464", json.get("adminId").asString());
        assertEquals("974180454301175808", json.get("identityId").asString());
        assertFalse(json.get("adminId").isNumber());
        assertFalse(json.get("identityId").isNumber());
    }
}
