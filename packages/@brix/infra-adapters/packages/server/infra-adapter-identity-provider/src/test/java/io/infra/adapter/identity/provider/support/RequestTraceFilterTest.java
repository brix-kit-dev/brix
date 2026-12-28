package io.infra.adapter.identity.provider.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import jakarta.servlet.ServletException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestTraceFilterTest {

    private final List<String> traces = new ArrayList<>();

    @AfterEach
    void clearLogContext() {
        MDC.clear();
    }

    /** The thread serves others afterwards. */
    @Test
    void theTraceIsThereForAsLongAsTheRequest() throws Exception {
        for (String outer : new String[] {null, "outer"}) {
            if (outer != null) {
                MDC.put("traceId", outer);
            }
            new RequestTraceFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(),
                    (request, response) -> traces.add(MDC.get("traceId")));
            assertThat(MDC.get("traceId")).isEqualTo(outer);
            assertThatThrownBy(() -> new RequestTraceFilter().doFilter(new MockHttpServletRequest(),
                    new MockHttpServletResponse(), (request, response) -> {
                        traces.add(MDC.get("traceId"));
                        throw new ServletException("broken");
                    })).hasMessage("broken");
            assertThat(MDC.get("traceId")).isEqualTo(outer);
        }
        assertThat(traces).hasSize(4).doesNotHaveDuplicates().allMatch(trace -> trace.matches("[0-9a-f]{32}"));
    }
}
