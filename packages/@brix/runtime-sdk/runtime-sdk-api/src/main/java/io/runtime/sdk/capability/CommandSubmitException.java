/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.capability;

import java.util.Map;

import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;

/**
 * Stable unchecked exception for typed command submission failures.
 *
 * <p>Each code declares its category, which sets the status an endpoint answers and whether a command handler that
 * fails with it rejects its own command (root BRX-RS-MANIFEST-022, BRX-RS-MESSAGE-030; standard-link plan queue item
 * 38, D225-D228). A code that refuses the sending plugin's own request is that plugin's defect, which the end caller
 * cannot fix: it is {@link ErrorCategory#INTERNAL} (D226). A user the sender acts for who lacks the owner's
 * permission is {@link ErrorCategory#DENIED}, so a command handler that runs into it rejects its command (D228). An
 * owner that is not on this host is {@link ErrorCategory#UNAVAILABLE}: it may be there later (D227). A failed
 * outbox append keeps its category and says why in its {@code reason}; an endpoint answers a database out of reach
 * 503 and a timeout 504 (D229). A payload over the size limit carries its size and the limit, in bytes, as
 * {@code size} and {@code limit} (D242).</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
public class CommandSubmitException extends BrixException {

    /**
     * Stable command error codes, each with its category.
     */
    public enum Code implements ErrorCode {
        /**
         * Sender command validation failed: a version outside the range the sender declares, a request type that is
         * not the one generated from the owner's contract, a payload that does not serialize or does not read back
         * (such as a number of more than 1,000 digits), or a tenant that is not a number. The sender's own defect
         * ({@link ErrorCategory#INTERNAL}, D226).
         */
        INVALID_COMMAND("command.invalid", ErrorCategory.INTERNAL),

        /**
         * The command's payload takes more than 262,144 UTF-8 bytes (256 KiB), as the platform's codec writes it or as
         * the transports carry it, with every number in plain notation. The sender's own defect
         * ({@link ErrorCategory#INTERNAL}, D226). The limit is the same on every host and transport and cannot be
         * configured (standard-link plan D242): a large content, such as a file, goes to {@link FileStorageCapability},
         * and the payload carries its reference.
         */
        PAYLOAD_TOO_LARGE("command.payload_too_large", ErrorCategory.INTERNAL),

        /**
         * A durable command was submitted without an active sender transaction ({@link ErrorCategory#INTERNAL}).
         */
        NO_ACTIVE_TRANSACTION("command.no_active_transaction", ErrorCategory.INTERNAL),

        /**
         * The sender transaction rolled back after the outbox append was staged ({@link ErrorCategory#INTERNAL}).
         */
        TRANSACTION_ROLLED_BACK("command.transaction_rolled_back", ErrorCategory.INTERNAL),

        /**
         * The canonical outbox append failed ({@link ErrorCategory#INTERNAL}). When the insert failed, the reason is
         * {@code unavailable} (an endpoint answers 503), {@code timeout} (504), {@code integrity} or {@code failure}.
         */
        OUTBOX_APPEND_FAILED("command.outbox_append_failed", ErrorCategory.INTERNAL),

        /**
         * Runtime rejected delivery because the command handler is unavailable ({@link ErrorCategory#UNAVAILABLE}).
         */
        HANDLER_OFFLINE("command.handler_offline", ErrorCategory.UNAVAILABLE),
        /**
         * The submitter's manifest does not declare the command type under commands.consumes
         * ({@link ErrorCategory#INTERNAL}).
         */
        UNDECLARED_COMMAND("command.undeclared", ErrorCategory.INTERNAL),
        /** No plugin on this host provides the command type ({@link ErrorCategory#UNAVAILABLE}, D227). */
        PROVIDER_MISSING("command.provider_missing", ErrorCategory.UNAVAILABLE),
        /**
         * The command names a tenant the submitter's unit of work does not reach ({@link ErrorCategory#INTERNAL}).
         */
        TENANT_UNREACHED("command.tenant_unreached", ErrorCategory.INTERNAL),
        /**
         * The owner accepts the command only on behalf of a user holding a permission, and the current caller is no
         * such user (standard-link plan L4.4; {@link ErrorCategory#DENIED}, D228).
         */
        ACCESS_DENIED("command.access_denied", ErrorCategory.DENIED);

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
     * Creates a command submit exception.
     *
     * @param errorCode stable error code
     * @param safeParameters non-sensitive safe parameters
     * @param cause internal cause
     */
    public CommandSubmitException(Code errorCode, Map<String, String> safeParameters, Throwable cause) {
        super(errorCode, safeParameters, cause);
    }
}
