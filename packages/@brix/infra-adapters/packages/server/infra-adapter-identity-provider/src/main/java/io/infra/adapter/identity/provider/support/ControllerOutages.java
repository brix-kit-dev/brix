package io.infra.adapter.identity.provider.support;

import java.util.Objects;
import java.util.function.Predicate;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.annotation.ExceptionHandlerMethodResolver;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Leaves to the {@link OutageFilter} what a controller of this adapter fails with and has no answer for. A host answers
 * for all its controllers at once, as a rule with a 500, and it would come first.
 *
 * @since 3.4.0
 */
public final class ControllerOutages implements HandlerExceptionResolver, Ordered {

    private final Predicate<Class<?>> controllers;

    /**
     * Creates the resolver.
     *
     * @param controllers the controllers whose failures are the filter's
     */
    public ControllerOutages(Predicate<Class<?>> controllers) {
        this.controllers = Objects.requireNonNull(controllers, "controllers must not be null");
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler,
                                         Exception failure) {
        if (failure instanceof RuntimeException unforeseen && !OutageFilter.isAboutTheRequest(unforeseen)
                && handler instanceof HandlerMethod method && controllers.test(method.getBeanType())
                && new ExceptionHandlerMethodResolver(method.getBeanType()).resolveMethod(unforeseen) == null) {
            throw unforeseen;
        }
        return null;
    }
}
