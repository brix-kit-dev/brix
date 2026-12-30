/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What became of this host's messages, for a platform operational module to show to an operator (root BRX-RS-HOST-025,
 * super-admin BRX-SA-OWNER-006; message page design §4). A module gets it from {@link RuntimeOperationalView#messages()}
 * when {@code privileges.allowlist} of its {@code platform-operational.yaml} names {@value #PRIVILEGE}.
 *
 * <p>It only reads: the owners' outboxes and inboxes, their records of commands, and what the broker tells of a
 * subscription without anyone joining it. It sends, replays and discards nothing, and names no table and no place at the
 * broker. A {@code BEST_EFFORT} event is in no outbox, so it is not among the messages.</p>
 *
 * <p>It gives two things apart, so that a module can ask a permission of its own for each. The overview and the way of one
 * message hold no payload and no partition key, which a plugin may make of a business number. A payload comes for one
 * message at a time, without the values its schema does not class as fit to show (root BRX-RS-SECURITY-009). The module
 * records each look in the platform audit before it gives anything of it away, and refuses when it cannot.</p>
 *
 * <p>A database that is out of reach, or takes too long, fails the call with the codes of the persistence capability. What
 * only one module's tables or the broker would have told does not fail an overview: it is {@code null}, and a module whose
 * outbox could not be read is named. A module this host left out counts as the others do.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public interface RuntimeMessageView {

    /** The privilege a module needs, by the name its descriptor lists it under. */
    String PRIVILEGE = "runtime.message-view";

    /** The most messages of a page, and the most each place lists of what has stopped there. */
    int PAGE_SIZE = 100;

    /** The {@link OperationalRuntimeException#diagnosticCode()} of a call for what no message can be. */
    String SEARCH_INVALID = "runtime_view.search_invalid";

    /** {@link Part#masked()} of a value whose schema does not say what class of data it is. */
    String UNCLASSIFIED = "unclassified";

    /** {@link Part#masked()} of a payload whose schema this host does not have. */
    String SCHEMA_UNKNOWN = "schema-unknown";

    /**
     * Looks at how many messages wait and have stopped, and at a page of the messages, the latest first.
     *
     * @param search which messages the page holds; the rest of the overview is always about all
     * @return the overview
     * @throws OperationalRuntimeException with {@link #SEARCH_INVALID}, before anything is read, when the search has a type
     *     or a number that is blank or holds a control character, a time before 1970 or after the year 9999, or an
     *     {@code olderThan} that no page gave
     */
    Overview overview(Search search);

    /**
     * Follows one message from its outbox to the modules that take it.
     *
     * @param messageId the message's number
     * @return its way, or empty when no outbox holds it, such as one sent longer ago than the outboxes keep it
     * @throws OperationalRuntimeException with {@link #SEARCH_INVALID} when the number is blank or holds a control character
     * @throws io.runtime.sdk.capability.PersistenceCapabilityException when no outbox that could be read holds
     *     it and another one could not: with the reason and the owner of that one, since the message may be there
     */
    Optional<Way> way(String messageId);

    /**
     * Reads one message's payload.
     *
     * @param messageId the message's number
     * @return the payload without what must not be shown, or empty when no outbox holds the message
     * @throws OperationalRuntimeException with {@link #SEARCH_INVALID} when the number is blank or holds a control character
     * @throws io.runtime.sdk.capability.PersistenceCapabilityException when no outbox that could be read holds
     *     it and another one could not: with the reason and the owner of that one, since the message may be there
     */
    Optional<Content> content(String messageId);

    /** An event, which any number of modules may take, or a command, which one module carries out. */
    enum Kind { EVENT, COMMAND }

    /** How far a message has come on its way out. */
    enum Status {
        /** In its outbox, not at the broker yet, also while it is being sent. */
        WAITING,
        /** At the broker. */
        SENT,
        /** It could not be sent, and waits in its outbox for an operator. */
        PARKED,
        /** An operator discarded it there: it is never sent. */
        DISCARDED
    }

    /** What a module did with a message. */
    enum Handling {
        /** An event: the module has a record of it, since it handled it or since an operator discarded it there. */
        RECORDED,
        /** A command the module carried out. */
        SUCCEEDED,
        /** A command that did not run, since an earlier one with its key and content did. */
        DUPLICATE,
        /** A command that did not run, since an earlier one has its key with other content. */
        CONFLICT,
        /** A command the module refused. */
        REJECTED,
        /** A command an operator discarded after the module had parked it. */
        DISCARDED,
        /** The module could not handle it, and it waits there for an operator. */
        PARKED,
        /**
         * It has no record of the message and has not parked it: it has not come to it yet, or takes this type only since
         * the message was sent.
         */
        NONE,
        /** This host cannot tell now: it knows of no record, and cannot read the records or what is parked. */
        UNKNOWN
    }

    /** Where a message stopped. */
    enum Place {
        /** In the outbox of the module that sends it. */
        OUTBOX,
        /** At a module that takes it. */
        SUBSCRIPTION
    }

    /**
     * Which messages a page holds; what is {@code null} leaves none out.
     *
     * @param messageType messages of this type
     * @param status messages that have come this far
     * @param messageId the message with this number
     * @param writtenBefore messages written to their outbox before this
     * @param olderThan {@link Overview#older()} of the page before this one
     */
    record Search(String messageType, Status status, String messageId, Instant writtenBefore, String olderThan) {

        /** The latest messages. */
        public static final Search LATEST = new Search(null, null, null, null, null);
    }

    /**
     * The messages as they are now.
     *
     * @param readAt when they were read
     * @param backlog how many wait and have stopped
     * @param subscriptions what each subscription has before it, by module and type
     * @param stopped what waits for an operator, the longest first, at most {@link #PAGE_SIZE} at each place
     * @param messages a page of the messages, the latest first; those of one moment by their numbers
     * @param older goes on after this page as {@link Search#olderThan()}; {@code null} after the last one
     * @param messageTypes the types this host's modules send and carry out
     * @param unread the modules whose outbox this host could not read, such as one it refused for its persistence: their
     *     messages are missing here
     */
    record Overview(Instant readAt, Backlog backlog, List<Subscription> subscriptions, List<Stopped> stopped,
            List<Message> messages, String older, List<String> messageTypes, List<String> unread) {

        /**
         * Creates an overview.
         */
        public Overview {
            Objects.requireNonNull(readAt, "readAt must not be null");
            Objects.requireNonNull(backlog, "backlog must not be null");
            subscriptions = List.copyOf(subscriptions);
            stopped = List.copyOf(stopped);
            messages = List.copyOf(messages);
            messageTypes = List.copyOf(messageTypes);
            unread = List.copyOf(unread);
        }
    }

    /**
     * How many messages wait and have stopped. A number is {@code null} when it is not known of every module: the others
     * alone would look like all.
     *
     * @param waiting messages in an outbox that are not at the broker yet, also while they are being sent
     * @param waitingSince when the one that waits longest was written; {@code null} when none waits, and when
     *     {@code waiting} is not known
     * @param unfinished messages at the broker that their subscriptions have not finished, at most
     * @param parkedInOutboxes messages that could not be sent
     * @param parkedAtSubscriptions messages their modules could not handle
     */
    record Backlog(Long waiting, Instant waitingSince, Long unfinished, Long parkedInOutboxes,
            Long parkedAtSubscriptions) {
    }

    /**
     * What a module takes, and has before it.
     *
     * @param moduleId the module
     * @param kind whether it handles an event or carries out a command
     * @param messageType the type
     * @param unfinished messages at the broker that it has not finished, at most: it stands at the first one, and may have
     *     finished later ones; {@code null} when the broker does not tell now
     * @param parked messages it could not handle; {@code null} while this host does not know it, as of a module it left out
     */
    record Subscription(String moduleId, Kind kind, String messageType, Long unfinished, Long parked) {
    }

    /**
     * A message that waits for an operator. A record at the broker that is no message, or cannot be one of its
     * subscription, has no number, type or tenant here: another program may write anything there.
     *
     * @param place where it stopped
     * @param moduleId the module that sends it, or that could not handle it
     * @param messageId its number, or {@code null} for a record that is no message
     * @param messageType its type, or {@code null} for a record that is no message
     * @param tenantId its tenant, or {@code null} for a platform message and a record that is no message
     * @param reasonCode why it stopped, or {@code null} when that is not known
     * @param attempts how often it was tried
     * @param since when it stopped
     */
    record Stopped(Place place, String moduleId, String messageId, String messageType, Long tenantId, String reasonCode,
            int attempts, Instant since) {
    }

    /**
     * A message in an outbox.
     *
     * @param messageId its number
     * @param kind whether it is an event or a command
     * @param messageType its type
     * @param publisher the module that sent it
     * @param tenantId its tenant, or {@code null} for a platform message
     * @param writtenAt when it was written to the outbox
     * @param status how far it has come
     * @param sentAt when it reached the broker, or {@code null}
     * @param stoppedAt when it was parked or discarded, or {@code null}
     * @param attempts how often it was tried to send it
     * @param reasonCode why the last try failed, or {@code REPUBLISHED} while a message waits that an operator has sent
     *     again; {@code null} when there is nothing to say
     * @param traceId its trace, as the logs name it, or {@code null}
     */
    record Message(String messageId, Kind kind, String messageType, String publisher, Long tenantId, Instant writtenAt,
            Status status, Instant sentAt, Instant stoppedAt, int attempts, String reasonCode, String traceId) {
    }

    /**
     * A message and the modules of this host that take it.
     *
     * @param message the message
     * @param subscribers one for each subscription to an event, or the module that carries out a command; empty when no
     *     module of this host takes it
     */
    record Way(Message message, List<Subscriber> subscribers) {

        /**
         * Creates a way.
         */
        public Way {
            Objects.requireNonNull(message, "message must not be null");
            subscribers = List.copyOf(subscribers);
        }
    }

    /**
     * What a module did with a message.
     *
     * @param moduleId the module
     * @param handling what it did
     * @param at when, or {@code null} when nothing is known of it
     * @param reasonCode why it refused, parked or discarded it, or {@code null}
     * @param attempts how often it tried a message it parked, otherwise 0
     */
    record Subscriber(String moduleId, Handling handling, Instant at, String reasonCode, int attempts) {
    }

    /**
     * A message with its payload.
     *
     * @param message the message
     * @param parts the payload as JSON, indented by two spaces, in pieces: put together they are the whole payload, with a
     *     gap for each value that must not be shown
     */
    record Content(Message message, List<Part> parts) {

        /**
         * Creates a content.
         */
        public Content {
            Objects.requireNonNull(message, "message must not be null");
            parts = List.copyOf(parts);
        }
    }

    /**
     * A piece of a payload: text, or a gap.
     *
     * @param text JSON to show as it is, or {@code null} for a gap
     * @param masked why the value here is not shown: the class its schema gives it, such as {@code personal},
     *     {@value #UNCLASSIFIED} or {@value #SCHEMA_UNKNOWN}; {@code null} for text
     */
    record Part(String text, String masked) {

        /**
         * Creates a piece.
         */
        public Part {
            if ((text == null) == (masked == null)) {
                throw new IllegalArgumentException("a part is either text or masked");
            }
        }

        /** Names no value: a payload is written to no log (root BRX-RS-HOST-025). */
        @Override
        public String toString() {
            return masked == null ? "Part[text]" : "Part[masked=" + masked + "]";
        }
    }
}
