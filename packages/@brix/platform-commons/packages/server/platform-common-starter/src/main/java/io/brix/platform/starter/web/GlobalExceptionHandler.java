/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.starter.web;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;

import org.apache.coyote.BadRequestException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.server.ResponseStatusException;

import io.brix.platform.common.dto.ApiResponse;
import io.brix.platform.common.exception.PlatformErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers what a Spring MVC controller of the host throws, the runtime's HTTP Dispatcher among them, and what Spring
 * refuses before or after it: as {@link ApiResponse} in JSON, whatever the caller's {@code Accept} header says.
 *
 * <p>What is wrong with the request is answered 4xx and costs the log one line. Anything else is a failure of the
 * host's: 5xx, and the log has its trace.</p>
 *
 * @author Brix Platform Authors Team
 * @since v2.1
 */
@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class GlobalExceptionHandler {
    
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    
    /**
     * Handle a request body that could not be read: one that is longer than the host takes (413), one that did not
     * arrive in the time the host waits for it (408), or one that is not what its content type says (400). A parameter
     * that is not of the type the controller takes is answered 400 too.
     *
     * @param ex what the reading of the body or the parameter failed with
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiResponse> handleHttpMessageNotReadableException(
            Exception ex, HttpServletRequest request) {

        HttpStatusCode refused = refusedBody(ex);
        return unreadable(refused != null ? refused : HttpStatus.BAD_REQUEST, ex, request);
    }

    /**
     * Handle a multipart body, or the parameters of a query or a form, that could not be read. Spring reads a multipart
     * body when a controller asks for its parts, or before it looks for one where the host's settings have it do so, and
     * Tomcat the parameters when a controller asks for the first one. The
     * caller is told 408 when the body did not arrive in time, 413 when it is too long and 400 when it is broken
     * (standard-link plan §11.1, point 45i). When it is the host that broke, the fallback answers.
     *
     * @param ex Spring's failure to read the parts, or Tomcat's to read the parameters
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler({MultipartException.class, InvalidParameterException.class})
    public ResponseEntity<ApiResponse> handleUnreadableRequest(Exception ex, HttpServletRequest request) {

        HttpStatusCode refused = refusedBody(ex);
        if (refused == null && ex instanceof ErrorResponse tooLong) {
            refused = tooLong.getStatusCode();
        }
        if (refused == null && requestIsBroken(ex)) {
            refused = ex instanceof InvalidParameterException parameters
                ? HttpStatusCode.valueOf(parameters.getErrorCode()) : HttpStatus.BAD_REQUEST;
        }
        return refused != null ? unreadable(refused, ex, request) : handleException(ex, request);
    }

    /**
     * Whether it is the request that broke. Tomcat fails then with a type of its own, also when the caller's connection
     * is gone; Spring or the JDK does with an illegal argument in the head of a part, or with characters that cannot be
     * decoded; and Spring alone does when a controller that takes a file got no parts. Anything else, such as a full
     * disk or a missing directory for uploads, is a failure of the host's.
     */
    private static boolean requestIsBroken(Throwable failure) {
        Throwable cause = firstCause(failure);
        return cause instanceof IllegalArgumentException || cause instanceof CharacterCodingException
            || cause instanceof MultipartException || cause.getClass().getName().startsWith("org.apache.");
    }

    /** What failed first, but Tomcat's own word that the request is bad rather than what it heard from the socket. */
    private static Throwable firstCause(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; depth < 32; depth++) {
            if (cause instanceof BadRequestException || cause.getCause() == null) {
                break;
            }
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * The status of a body that the host refused to hand on, one longer than it takes or one that did not arrive in
     * time: the read failed with an I/O failure that knows its status (standard-link plan §11.1, hardening item 6,
     * D280; point 2a, D281).
     *
     * @param failure what the request failed with
     * @return the status, or {@code null} when nothing refused the body
     */
    private static HttpStatusCode refusedBody(Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 32; depth++, cause = cause.getCause()) {
            if (cause instanceof IOException && cause instanceof ErrorResponse refusal) {
                return refusal.getStatusCode();
            }
        }
        return null;
    }

    private static ResponseEntity<ApiResponse> unreadable(
            HttpStatusCode status, Exception failure, HttpServletRequest request) {
        PlatformErrorCode errorCode = responseStatusErrorCode(status.value());
        // The type of what failed and not its message, which can have the caller's values in it.
        log.warn("[GlobalExceptionHandler] Request not readable: status={}, code={}, cause={}, path={}",
            status.value(), errorCode.getCode(), firstCause(failure).getClass().getName(), request.getRequestURI());
        return answer(status, HttpHeaders.EMPTY, errorCode, errorCode.getMessage());
    }

    private static PlatformErrorCode responseStatusErrorCode(int statusCode) {
        return switch (statusCode) {
            case 400 -> PlatformErrorCode.INVALID_PARAMETER;
            case 401 -> PlatformErrorCode.UNAUTHORIZED;
            case 403 -> PlatformErrorCode.FORBIDDEN;
            case 404 -> PlatformErrorCode.RESOURCE_NOT_FOUND;
            case 408 -> PlatformErrorCode.REQUEST_TIMEOUT;
            case 409 -> PlatformErrorCode.DUPLICATED_OPERATION;
            case 413 -> PlatformErrorCode.REQUEST_TOO_LARGE;
            case 429 -> PlatformErrorCode.RATE_LIMIT_EXCEEDED;
            case 503 -> PlatformErrorCode.CAPABILITY_UNAVAILABLE;
            default -> statusCode >= 500
                    ? PlatformErrorCode.INTERNAL_ERROR
                    : PlatformErrorCode.INVALID_PARAMETER;
        };
    }
    
    /**
     * Handle everything else. An exception that knows its status keeps it: one that a controller throws, as the HTTP
     * Dispatcher does for a path that no plugin published, and each refusal of Spring's own, such as that of a method,
     * a content type or an {@code Accept} header that nothing serves, or of a parameter that is missing (standard-link
     * plan §11.1, point 45j-4).
     *
     * @param ex Exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse> handleException(
            Exception ex, HttpServletRequest request) {

        // A controller that reads the body itself gets the refusal of a body too long or too late as it is.
        HttpStatusCode refused = refusedBody(ex);
        if (refused != null) {
            return unreadable(refused, ex, request);
        }
        if (ex instanceof ErrorResponse known) {
            return withItsStatus(known, ex, request);
        }

        log.error("[GlobalExceptionHandler] Unknown exception, path: {}", 
            request.getRequestURI(), ex);
        return answer(HttpStatus.INTERNAL_SERVER_ERROR, HttpHeaders.EMPTY, PlatformErrorCode.INTERNAL_ERROR,
            "Internal server error, please try again later");
    }

    private static ResponseEntity<ApiResponse> withItsStatus(
            ErrorResponse known, Exception ex, HttpServletRequest request) {
        HttpStatusCode status = known.getStatusCode();
        PlatformErrorCode errorCode = responseStatusErrorCode(status.value());
        if (status.is5xxServerError()) {
            log.error("[GlobalExceptionHandler] Request failed: status={}, code={}, path={}",
                status.value(), errorCode.getCode(), request.getRequestURI(), ex);
        } else {
            log.warn("[GlobalExceptionHandler] Request refused: status={}, code={}, cause={}, path={}",
                status.value(), errorCode.getCode(), ex.getClass().getName(), request.getRequestURI());
        }
        // Spring's words are for the caller, such as the name of a missing parameter; a controller's reason may not be.
        String detail = ex instanceof ResponseStatusException ? null : known.getBody().getDetail();
        return answer(status, known.getHeaders(), errorCode, detail != null ? detail : errorCode.getMessage());
    }

    private static ResponseEntity<ApiResponse> answer(
            HttpStatusCode status, HttpHeaders headers, PlatformErrorCode errorCode, String message) {
        return ResponseEntity.status(status).headers(headers).contentType(MediaType.APPLICATION_JSON)
            .body(ApiResponse.failure(errorCode, message));
    }
}
