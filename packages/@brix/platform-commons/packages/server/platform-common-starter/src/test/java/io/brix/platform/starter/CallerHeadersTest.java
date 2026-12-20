/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.platform.starter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The host's log does not repeat what a caller says of itself in its headers. Until point 45j-1 of the convergence list
 * (standard-link plan §11.1) the starter logged every call of a controller, the runtime's HTTP Dispatcher among them,
 * with the user and the request id the caller named, signed in or not, in front of the address it came from.
 */
@ExtendWith(OutputCaptureExtension.class)
class CallerHeadersTest {

    @EnableAutoConfiguration
    private static final class Host {

        @Bean
        Greeting greeting() {
            return new Greeting();
        }
    }

    @RestController
    static class Greeting {

        @GetMapping("/greeting")
        String greet() {
            return "hello";
        }
    }

    @Test
    void theHostsLogDoesNotRepeatThem(CapturedOutput log) {
        new WebApplicationContextRunner().withUserConfiguration(Host.class).run(host ->
                MockMvcBuilders.webAppContextSetup(host).build()
                        .perform(get("/greeting").header("X-User-ID", "7, ip=10.9.8.7").header("X-Request-ID", "chosen-id"))
                        .andExpect(status().isOk()));

        assertThat(log.getAll()).doesNotContain("10.9.8.7", "chosen-id");
    }
}
