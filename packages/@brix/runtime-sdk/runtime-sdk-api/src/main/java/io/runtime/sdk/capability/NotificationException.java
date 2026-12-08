package io.runtime.sdk.capability;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * Stable exception for notification capability failures.
 *
 * <p>Each code declares its category, which sets the status an endpoint answers and whether a command handler that
 * fails with it rejects its own command (root BRX-RS-MANIFEST-022, BRX-RS-MESSAGE-030; standard-link plan queue item
 * 38, D225-D227). A request or template the plugin got wrong is the plugin's defect, which the end caller cannot
 * fix ({@link ErrorCategory#INTERNAL}, D226). A message the delivery channel did not take is
 * {@link ErrorCategory#UNAVAILABLE}, like a failed external call (D227): root BRX-RS-ERROR-017 gives a refusal, an
 * error and a timeout of the channel the one code {@code notification.delivery.failed}.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public class NotificationException extends BrixException {

    /**
     * Notification error catalogue, each code with its category.
     */
    public enum Code implements ErrorCode {
        /** The plugin's request is not valid ({@link ErrorCategory#INTERNAL}, D226). */
        REQUEST_INVALID("notification.request.invalid", ErrorCategory.INTERNAL),
        /** The request names a template that does not exist ({@link ErrorCategory#INTERNAL}, D226). */
        TEMPLATE_NOT_FOUND("notification.template.not_found", ErrorCategory.INTERNAL),
        /** The template cannot be rendered with the request ({@link ErrorCategory#INTERNAL}, D226). */
        TEMPLATE_INVALID("notification.template.invalid", ErrorCategory.INTERNAL),
        /**
         * The delivery channel is not available: its adapter refuses a configuration it cannot deliver with safely
         * ({@link ErrorCategory#UNAVAILABLE}, D227).
         */
        DELIVERY_UNAVAILABLE("notification.delivery.unavailable", ErrorCategory.UNAVAILABLE),
        /**
         * The delivery channel refused the message, failed or timed out (root BRX-RS-ERROR-017;
         * {@link ErrorCategory#UNAVAILABLE}, D227).
         */
        DELIVERY_FAILED("notification.delivery.failed", ErrorCategory.UNAVAILABLE);

        private final String wireCode;
        private final ErrorCategory category;

        Code(String wireCode, ErrorCategory category) {
            this.wireCode = wireCode;
            this.category = category;
        }

        @Override
        public String wireCode() {
            return wireCode;
        }

        @Override
        public ErrorCategory category() {
            return category;
        }
    }

    /**
     * Creates a notification exception.
     *
     * @param errorCode stable notification error code
     * @param safeParameters non-sensitive parameters safe for external envelopes
     * @param cause internal cause
     */
    public NotificationException(Code errorCode, Map<String, String> safeParameters, Throwable cause) {
        super(errorCode, safeParameters, cause);
    }

    /**
     * Creates a notification exception without an internal cause.
     *
     * @param errorCode stable notification error code
     * @param safeParameters non-sensitive parameters safe for external envelopes
     */
    public NotificationException(Code errorCode, Map<String, String> safeParameters) {
        this(errorCode, safeParameters, null);
    }
}
