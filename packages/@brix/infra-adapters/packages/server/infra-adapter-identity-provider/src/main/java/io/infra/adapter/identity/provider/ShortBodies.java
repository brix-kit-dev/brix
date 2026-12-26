package io.infra.adapter.identity.provider;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

/**
 * Has the hosted login and the BFF take short bodies only, and answers a longer one 413. Their requests are a few short
 * fields, and Spring reads the body before the controller has seen who sends it (root {@code BRX-RS-SECURITY-001}).
 *
 * @since 3.4.0
 */
@ControllerAdvice(basePackageClasses = ShortBodies.class)
final class ShortBodies extends RequestBodyAdviceAdapter {

    /** As much as an endpoint of the runtime takes from a caller nobody has verified. */
    private static final int LONGEST = 16 * 1024;

    @Override
    public boolean supports(MethodParameter parameter, Type target,
                            Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type target,
                                           Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        byte[] body = message.getBody().readNBytes(LONGEST + 1);
        if (body.length > LONGEST) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        return new HttpInputMessage() {
            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(body);
            }

            @Override
            public HttpHeaders getHeaders() {
                return message.getHeaders();
            }
        };
    }
}
