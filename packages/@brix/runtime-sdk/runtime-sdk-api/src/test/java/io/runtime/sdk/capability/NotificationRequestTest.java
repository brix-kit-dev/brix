package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

class NotificationRequestTest {

    @Test
    void toStringMasksRecipientAndVariables() {
        NotificationRequest request = new NotificationRequest(
                10L,
                "admin@example.invalid",
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_INITIAL,
                "en-US",
                Map.of("setupUrl", "https://setup.example.invalid/token/raw-secret"));

        String output = request.toString();

        assertTrue(output.contains("a***@e***.invalid"));
        assertTrue(output.contains("setupUrl"));
        assertFalse(output.contains("admin@example.invalid"));
        assertFalse(output.contains("raw-secret"));
        assertFalse(output.contains("https://setup.example.invalid"));
    }

    @Test
    void rejectsInvalidVariableName() {
        assertThrows(NotificationException.class, () -> new NotificationRequest(
                null,
                "admin@example.invalid",
                NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_INITIAL,
                "en-US",
                Map.of("../setupUrl", "https://setup.example.invalid/token/raw-secret")));
    }

    /** One way to send, which each provider writes itself (root BRX-RS-ERROR-017; convergence list point 45v-11). */
    @Test
    void aNotificationIsSentInOneWay() {
        List<Method> ways = Arrays.stream(NotificationCapability.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers())).toList();

        assertEquals(List.of("send(NotificationRequest)"), ways.stream()
                .map(method -> method.getName() + Arrays.stream(method.getParameterTypes())
                        .map(Class::getSimpleName).collect(Collectors.joining(", ", "(", ")"))).toList());
        assertFalse(ways.get(0).isDefault(), "a provider that leaves it out does not compile");
    }
}
