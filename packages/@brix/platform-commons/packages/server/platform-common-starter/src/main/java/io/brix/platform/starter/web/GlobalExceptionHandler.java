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
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.coyote.BadRequestException;
import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.server.ResponseStatusException;

import io.brix.platform.common.dto.ApiResponse;
import io.brix.platform.common.exception.MissingRequiredCapabilityException;
import io.brix.platform.common.exception.PlatformErrorCode;
import io.brix.platform.common.exception.PlatformException;
import io.brix.platform.common.exception.TenantRequiredException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * v2.1 Global Exception Handler
 * 
 * <p>Uniformly handles all exceptions thrown from controllers, returns standard ApiResponse format</p>
 * 
 * <p>Exception types handled:</p>
 * <ul>
 *   <li>PlatformException - Platform business exception</li>
 *   <li>MissingRequiredCapabilityException - Required capability unavailable (R10.3)</li>
 *   <li>TenantRequiredException - Missing tenant context (R10.3)</li>
 *   <li>MethodArgumentNotValidException - Parameter validation exception</li>
 *   <li>BindException - Parameter binding exception</li>
 *   <li>MissingServletRequestParameterException - Missing request parameter</li>
 *   <li>MethodArgumentTypeMismatchException - Parameter type mismatch</li>
 *   <li>HttpRequestMethodNotSupportedException - HTTP method not supported</li>
 *   <li>HttpMediaTypeNotSupportedException - Media type not supported</li>
 *   <li>HttpMessageNotReadableException - Request body too long, too late or not what its content type says</li>
 *   <li>MultipartException, InvalidParameterException - Multipart body or parameters that cannot be read</li>
 *   <li>NoHandlerFoundException - Resource not found</li>
 *   <li>Exception - Fallback handling for unknown exceptions; a body longer than the host takes that a controller
 *   read itself is answered as above</li>
 * </ul>
 * 
 * @author Brix Platform Authors Team
 * @since v2.1
 */
@RestControllerAdvice
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
// IMPORTANT: This is a catch-all fallback advice. It MUST run with the lowest
// precedence so that domain-specific @RestControllerAdvice beans are consulted
// first. With HIGHEST_PRECEDENCE, this advice's @ExceptionHandler(Exception.class)
// handler would short-circuit specific advices (Spring resolves matching handlers
// advice-by-advice in @Order, not by exception specificity across advices),
// causing domain exceptions to surface as 500 "Unknown exception" instead of
// their intended HTTP status (e.g. 401 invalid credentials, 403 forbidden).
@Order(Ordered.LOWEST_PRECEDENCE)
public class GlobalExceptionHandler {
    
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    
    /**
     * Handle platform business exception
     * 
     * @param ex Platform exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(PlatformException.class)
    public ResponseEntity<ApiResponse<Void>> handlePlatformException(
            PlatformException ex, HttpServletRequest request) {
        
        log.warn("[GlobalExceptionHandler] Business exception: {} - {}, path: {}", 
            ex.getErrorCode().getCode(), ex.getMessage(), request.getRequestURI());
        
        // Determine HTTP status code based on error code
        HttpStatus status = HttpStatus.valueOf(ex.getErrorCode().getHttpStatus());
        
        ApiResponse<Void> response = ApiResponse.failure(
            ex.getErrorCode(),
            ex.getMessage()
        );
        
        return ResponseEntity.status(status).body(response);
    }
    
    /**
     * Handle missing required capability exception (R10.3 / R2.7).
     *
     * <p>Thrown when a required Runtime Shell capability is not registered.
     * Returns 503 (Service Unavailable) because the platform cannot fulfil
     * the request without the missing capability.</p>
     *
     * @param ex Missing capability exception
     * @param request HTTP request
     * @return 503 error response
     * @since 3.2.0
     */
    @ExceptionHandler(MissingRequiredCapabilityException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingCapabilityException(
            MissingRequiredCapabilityException ex, HttpServletRequest request) {
        
        log.error("[GlobalExceptionHandler] Missing required capability: {}, path: {}",
            ex.getCapabilityName(), request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.CAPABILITY_UNAVAILABLE,
            ex.getMessage()
        );
        
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(response);
    }
    
    /**
     * Handle tenant context required exception (R10.3 / R16).
     *
     * <p>Thrown when a tenant-scoped operation is attempted without a
     * resolvable tenant context. Returns 403 (Forbidden) to signal
     * that the request structure is valid but tenant identification
     * is missing.</p>
     *
     * @param ex Tenant required exception
     * @param request HTTP request
     * @return 403 error response
     * @since 3.2.0
     */
    @ExceptionHandler(TenantRequiredException.class)
    public ResponseEntity<ApiResponse<Void>> handleTenantRequiredException(
            TenantRequiredException ex, HttpServletRequest request) {
        
        log.warn("[GlobalExceptionHandler] Tenant context required, path: {}",
            request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.TENANT_REQUIRED,
            ex.getMessage()
        );
        
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(response);
    }
    
    /**
     * Handle parameter validation exception (triggered by @Valid annotation)
     * 
     * @param ex Parameter validation exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        
        // Collect all validation errors
        Map<String, String> errors = ex.getBindingResult().getFieldErrors()
            .stream()
            .collect(Collectors.toMap(
                FieldError::getField,
                error -> error.getDefaultMessage() != null ? error.getDefaultMessage() : "Validation failed",
                (existing, replacement) -> existing
            ));
        
        log.warn("[GlobalExceptionHandler] Parameter validation failed: {}, path: {}", 
            errors, request.getRequestURI());
        
        // Concatenate error info into message
        String errorMessage = "Parameter validation failed: " + errors.entrySet().stream()
            .map(e -> e.getKey() + " - " + e.getValue())
            .collect(Collectors.joining("; "));
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INVALID_PARAMETER,
            errorMessage
        );
        
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }
    
    /**
     * Handle parameter binding exception (form submission)
     * 
     * @param ex Binding exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiResponse<Void>> handleBindException(
            BindException ex, HttpServletRequest request) {
        
        Map<String, String> errors = ex.getFieldErrors()
            .stream()
            .collect(Collectors.toMap(
                FieldError::getField,
                error -> error.getDefaultMessage() != null ? error.getDefaultMessage() : "Binding failed",
                (existing, replacement) -> existing
            ));
        
        log.warn("[GlobalExceptionHandler] Parameter binding failed: {}, path: {}", 
            errors, request.getRequestURI());
        
        // Concatenate error info into message
        String errorMessage = "Parameter binding failed: " + errors.entrySet().stream()
            .map(e -> e.getKey() + " - " + e.getValue())
            .collect(Collectors.joining("; "));
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INVALID_PARAMETER,
            errorMessage
        );
        
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }
    
    /**
     * Handle missing request parameter exception
     * 
     * @param ex Missing parameter exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParameterException(
            MissingServletRequestParameterException ex, HttpServletRequest request) {
        
        String message = String.format("Missing required parameter: %s (type: %s)", 
            ex.getParameterName(), ex.getParameterType());
        
        log.warn("[GlobalExceptionHandler] {}, path: {}", message, request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INVALID_PARAMETER,
            message
        );
        
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }
    
    /**
     * Handle parameter type mismatch exception
     * 
     * @param ex Type mismatch exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatchException(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        
        String message = String.format("Parameter type mismatch: %s (expected type: %s)", 
            ex.getName(), 
            ex.getRequiredType() != null ? ex.getRequiredType().getSimpleName() : "unknown");
        
        log.warn("[GlobalExceptionHandler] {}, path: {}", message, request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INVALID_PARAMETER,
            message
        );
        
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }
    
    /**
     * Handle HTTP method not supported exception
     * 
     * @param ex Method not supported exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupportedException(
            HttpRequestMethodNotSupportedException ex, HttpServletRequest request) {
        
        String message = String.format("HTTP method not supported: %s", ex.getMethod());
        
        log.warn("[GlobalExceptionHandler] {}, path: {}", message, request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INTERNAL_ERROR,
            message
        );
        
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(response);
    }
    
    /**
     * Handle media type not supported exception
     * 
     * @param ex Media type not supported exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMediaTypeNotSupportedException(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        
        String message = String.format("Media type not supported: %s", ex.getContentType());
        
        log.warn("[GlobalExceptionHandler] {}, path: {}", message, request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INTERNAL_ERROR,
            message
        );
        
        return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(response);
    }
    
    /**
     * Handle resource not found exception (controller mapping)
     * 
     * @param ex Not found exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFoundException(
            NoHandlerFoundException ex, HttpServletRequest request) {
        
        String message = String.format("Resource not found: %s %s", 
            ex.getHttpMethod(), ex.getRequestURL());
        
        log.warn("[GlobalExceptionHandler] {}", message);
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.RESOURCE_NOT_FOUND,
            message
        );
        
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(response);
    }

    /**
     * Handle static resource not found exception.
     *
     * <p>Thrown by Spring's static resource handler when a requested resource
     * does not exist (e.g., plugin remoteEntry.js on a backend that doesn't
     * serve frontend assets). Returns 404 instead of falling through to the
     * catch-all 500 handler.</p>
     *
     * @param ex Static resource not found exception
     * @param request HTTP request
     * @return 404 error response
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResourceFoundException(
            NoResourceFoundException ex, HttpServletRequest request) {
        
        log.debug("[GlobalExceptionHandler] Static resource not found: {}", 
            request.getRequestURI());
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.RESOURCE_NOT_FOUND,
            "Resource not found"
        );
        
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(response);
    }

    /**
     * Handle a request body that could not be read: one that is longer than the host takes (413), one that did not
     * arrive in the time the host waits for it (408), or one that is not what its content type says (400).
     *
     * @param ex what the reading of the body failed with
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadableException(
            HttpMessageNotReadableException ex, HttpServletRequest request) {

        HttpStatusCode refused = refusedBody(ex);
        return unreadable(refused != null ? refused : HttpStatus.BAD_REQUEST, ex, request);
    }

    /**
     * Handle a multipart body, or the parameters of a query or a form, that could not be read. Spring reads a multipart
     * body before it looks for a controller, and Tomcat the parameters when a controller asks for the first one. The
     * caller is told 408 when the body did not arrive in time, 413 when it is too long and 400 when it is broken
     * (standard-link plan §11.1, point 45i). When it is the host that broke, the fallback answers.
     *
     * @param ex Spring's failure to read the parts, or Tomcat's to read the parameters
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler({MultipartException.class, InvalidParameterException.class})
    public ResponseEntity<ApiResponse<Void>> handleUnreadableRequest(Exception ex, HttpServletRequest request) {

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

    private static ResponseEntity<ApiResponse<Void>> unreadable(
            HttpStatusCode status, Exception failure, HttpServletRequest request) {
        PlatformErrorCode errorCode = responseStatusErrorCode(status.value());
        // The type of what failed and not its message, which can have the caller's values in it.
        log.warn("[GlobalExceptionHandler] Request not readable: status={}, code={}, cause={}, path={}",
            status.value(), errorCode.getCode(), firstCause(failure).getClass().getName(), request.getRequestURI());

        ApiResponse<Void> response = ApiResponse.failure(
            errorCode,
            errorCode.getMessage()
        );

        return ResponseEntity.status(status).body(response);
    }

    /**
     * Handle framework exceptions that already carry a stable HTTP status.
     *
     * <p>Runtime Shell endpoint dispatch uses this path for unpublished routes.
     * Preserve the 4xx/5xx status instead of letting the catch-all handler
     * convert client-visible routing failures into PLATFORM-S-001.</p>
     *
     * @param ex status exception
     * @param request HTTP request
     * @return status-preserving error response
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleResponseStatusException(
            ResponseStatusException ex, HttpServletRequest request) {

        int statusCode = ex.getStatusCode().value();
        PlatformErrorCode errorCode = responseStatusErrorCode(statusCode);
        log.warn("[GlobalExceptionHandler] Response status exception: status={}, code={}, path={}",
            statusCode, errorCode.getCode(), request.getRequestURI());

        ApiResponse<Void> response = ApiResponse.failure(
            errorCode,
            errorCode.getMessage()
        );

        return ResponseEntity.status(ex.getStatusCode()).body(response);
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
     * Fallback handler for unknown exceptions
     * 
     * @param ex Exception
     * @param request HTTP request
     * @return Error response
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(
            Exception ex, HttpServletRequest request) {

        // A controller that reads the body itself gets the refusal of a body too long or too late as it is.
        HttpStatusCode refused = refusedBody(ex);
        if (refused != null) {
            return unreadable(refused, ex, request);
        }

        log.error("[GlobalExceptionHandler] Unknown exception, path: {}", 
            request.getRequestURI(), ex);
        
        ApiResponse<Void> response = ApiResponse.failure(
            PlatformErrorCode.INTERNAL_ERROR,
            "Internal server error, please try again later"
        );
        
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(response);
    }
}
