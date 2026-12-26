/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.endpoint;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotSupportedException;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

/**
 * The body of a servlet request to the {@link RuntimeShellEndpointController}, read only when the dispatcher asks
 * (root BRX-RS-MANIFEST-022, 3.4.0; standard-link plan queue item 10, Q10b, D130 to D132).
 *
 * <p>It reads JSON only, {@code application/json} and {@code application/*+json}, and as Spring's JSON converter read
 * it before: in the charset the content type names (UTF-8 when it names none), an empty body being no body. It reads
 * the text once, into a tree that keeps every decimal digit (queue item 7, D123; convergence list point 45k-2b-2). A
 * body that is not JSON text, such as one of white space only, is an invalid request (D131); the JSON text {@code null}
 * is a body, which is not an object. A body of another content type is not read (D132): a {@code POST}, {@code PUT} or
 * {@code PATCH} with one fails, as one with a {@code Content-Type} that does not parse, or with a body and no
 * {@code Content-Type}, does; any other method's body is ignored, as Spring ignored it. A body longer than the host
 * takes fails as too large (D280), and one that does not arrive in the time the host waits for it as late (D281; both
 * {@link RequestBodyLimitFilter}). A body that cannot be read, such as one whose chunks the servlet container refuses,
 * is an invalid request whether or not the request names a content type: the call does not go on as one without a
 * body.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
final class ServletRequestBody implements EndpointRequestBody {

    /** The methods whose body has to be readable; Spring ignores any other method's body it cannot read. */
    private static final Set<String> BODY_METHODS = Set.of("POST", "PUT", "PATCH");

    /** The charsets that Spring's JSON converter leaves Jackson to find in the bytes; it decodes any other first. */
    private static final Set<String> FOUND_IN_THE_BYTES = Set.of(
        "US-ASCII", "UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE", "UTF-32", "UTF-32BE", "UTF-32LE");

    /** The content types this body is read in: what Spring's JSON converter reads. */
    static final List<MediaType> JSON_TYPES = List.of(MediaType.APPLICATION_JSON, new MediaType("application", "*+json"));

    /**
     * How many tokens a body has at most: its names, its values, and the start and the end of each object and array. The
     * host's limit counts the bytes of the text only.
     */
    private static final int MOST_TOKENS = 100_000;

    /** A body that is not JSON text (D131): the whole body, without anything of what it held. */
    private static final List<Map<String, String>> NOT_JSON = List.of(Map.of("path", "$", "rule", "json"));

    private final HttpServletRequest request;
    private final ObjectReader exact;
    private byte[] received;
    private boolean read;
    private JsonNode tree;

    /**
     * Creates the body of a request; nothing is read yet.
     *
     * @param request the request
     * @param json the host's mapper
     */
    ServletRequestBody(HttpServletRequest request, ObjectMapper json) {
        this.request = Objects.requireNonNull(request, "request must not be null");
        this.exact = EndpointNumbers.exactReader(Objects.requireNonNull(json, "json must not be null"));
    }

    @Override
    public int receive(int longest) {
        if (received == null) {
            received = isJson(mediaType()) ? bytes(longest) : new byte[0];
        }
        return received.length;
    }

    @Override
    public JsonNode read(int longest) {
        if (!read) {
            tree = readTree(longest);
            received = null;
            read = true;
        }
        return tree;
    }

    private MediaType mediaType() {
        String header = request.getContentType();
        try {
            return header == null || header.isEmpty() ? null : MediaType.parseMediaType(header);
        } catch (InvalidMediaTypeException unparsed) {
            throw new EndpointMediaTypeUnsupportedException(header, method(request), unparsed);
        }
    }

    private static boolean isJson(MediaType type) {
        return type != null && JSON_TYPES.stream().anyMatch(json -> json.includes(type));
    }

    private JsonNode readTree(int longest) {
        String method = method(request);
        MediaType type = mediaType();
        if (isJson(type)) {
            if (receive(longest) == 0) {
                return null;
            }
            byte[] bytes = received;
            Charset charset = type.getCharset() != null ? type.getCharset() : StandardCharsets.UTF_8;
            boolean found = FOUND_IN_THE_BYTES.contains(charset.name());
            JsonNode body;
            try {
                refuseTooManyTokens(found ? exact.createParser(bytes) : exact.createParser(text(bytes, charset)));
                body = found ? exact.readTree(bytes) : exact.readTree(text(bytes, charset));
            } catch (JacksonException notJson) {
                throw new EndpointRequestInvalidException(NOT_JSON);
            }
            if (body == null || body.isMissingNode()) {
                // White space only: no JSON text.
                throw new EndpointRequestInvalidException(NOT_JSON);
            }
            return body;
        }
        if (!BODY_METHODS.contains(method)) {
            return null;
        }
        if (type == null && !hasBody()) {
            return null;
        }
        throw new EndpointMediaTypeUnsupportedException(request.getContentType(), method, null);
    }

    /** Reads up to the end of the body's value: what comes after it is the tree's reader's to judge, by the host's settings. */
    private static void refuseTooManyTokens(JsonParser body) {
        try (body) {
            int count = 0;
            while (body.nextToken() != null) {
                if (++count > MOST_TOKENS) {
                    throw new EndpointRequestTooLargeException();
                }
                if (body.streamReadContext().inRoot()) {
                    return;
                }
            }
        }
    }

    /** Fails at bytes that are not of the charset, instead of reading another character for them (point 4e of the 22). */
    private static Reader text(byte[] bytes, Charset charset) {
        return new InputStreamReader(new ByteArrayInputStream(bytes), charset.newDecoder());
    }

    private byte[] bytes(int longest) {
        if (request.getContentLengthLong() > longest) {
            throw new EndpointRequestTooLargeException();
        }
        try (InputStream body = request.getInputStream()) {
            byte[] bytes = body == null ? new byte[0]
                : body.readNBytes((int) Math.min(longest + 1L, Integer.MAX_VALUE));
            if (bytes.length > longest) {
                throw new EndpointRequestTooLargeException();
            }
            return bytes;
        } catch (RequestBodyTooLargeException tooLarge) {
            throw new EndpointRequestTooLargeException();
        } catch (RequestBodyTimeoutException late) {
            throw new EndpointRequestTimeoutException();
        } catch (IOException unreadable) {
            throw new EndpointRequestInvalidException(NOT_JSON);
        }
    }

    private boolean hasBody() {
        try {
            InputStream body = request.getInputStream();
            return body != null && body.read() != -1;
        } catch (RequestBodyTooLargeException tooLarge) {
            return true;
        } catch (RequestBodyTimeoutException late) {
            throw new EndpointRequestTimeoutException();
        } catch (IOException unreadable) {
            throw new EndpointRequestInvalidException(NOT_JSON);
        }
    }

    /**
     * Returns the exception with which Spring refuses a content type it does not read, so that the host answers the
     * call as it answers that exception (D132).
     *
     * @param unsupported what the dispatcher failed with
     * @return Spring's exception
     */
    static HttpMediaTypeNotSupportedException unsupported(EndpointMediaTypeUnsupportedException unsupported) {
        if (unsupported.getCause() instanceof InvalidMediaTypeException unparsed) {
            return new HttpMediaTypeNotSupportedException(unparsed.getMessage(), JSON_TYPES);
        }
        MediaType type = unsupported.contentType() == null || unsupported.contentType().isEmpty()
            ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(unsupported.contentType());
        return new HttpMediaTypeNotSupportedException(type, JSON_TYPES, HttpMethod.valueOf(unsupported.method()));
    }

    private static String method(HttpServletRequest request) {
        String method = request.getMethod();
        return method == null ? "" : method.toUpperCase(Locale.ROOT);
    }
}
