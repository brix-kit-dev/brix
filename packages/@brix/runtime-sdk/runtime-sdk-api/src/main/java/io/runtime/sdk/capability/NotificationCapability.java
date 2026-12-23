package io.runtime.sdk.capability;

import io.runtime.sdk.annotation.Since;

/**
 * Capability contract for platform security notifications.
 *
 * <p>The platform-admin setup flow uses this contract to deliver setup links
 * without exposing setup tokens in REST responses. Implementations may use
 * SMTP, an enterprise notification service, or another host-provided channel.</p>
 *
 * <p>Delivery semantics (root BRX-RS-ERROR-017): a request or template that is
 * not right fails when it is sent. Sent inside a unit of work, a notification
 * goes out at the last moment before that unit of work commits, after all of its
 * writes, and in the order the unit of work sent them; returning from a send
 * therefore does not mean it went out. If the channel refuses one, fails or times
 * out, the rest are not sent and the unit of work rolls back with
 * {@code notification.delivery.failed}; a unit of work that rolls back for another
 * reason sends none. Sent outside a unit of work, a notification goes out at once.
 * Nothing is retried by the capability: a retry comes from the caller, and a
 * caller that resends for the same purpose voids the tokens it sent before. A
 * notification that went out just before a failed commit or a crash cannot be
 * called back, and acceptance by the channel does not mean the recipient got it.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
@Since("3.2.0")
public interface NotificationCapability {

    /**
     * Sends one managed notification.
     *
     * @param request the recipient, the template and its variables
     * @throws NotificationException at once when the request or the template is not right; and with
     *     {@code notification.delivery.failed} when the channel does not take it, outside a unit of
     *     work from this call, inside one from its commit
     */
    void send(NotificationRequest request);
}
