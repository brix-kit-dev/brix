/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.bootstrap;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import jakarta.servlet.ServletException;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.util.NetMask;
import org.apache.catalina.valves.RemoteIpValve;
import org.apache.tomcat.util.buf.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.tomcat.TomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

/**
 * Decides whose word the host takes for the address of a caller (standard-link plan §11.1, point 45c-5, D290; root
 * BRX-RS-SECURITY-001: a place in the network is no reason to trust a call). The limits on requests and on failed
 * logins, the login records and the audits go by that address, which every part of the host asks the servlet request
 * for. It is the address that connected, unless the host names that one in
 * {@code brix.runtime-shell.trusted-proxies}: then the {@code X-Forwarded-For} of the proxy names the caller, and its
 * {@code X-Forwarded-Proto} the scheme the caller used. A proxy adds the address it got the call from after whatever
 * the caller wrote itself, so the last one that is none of the host's proxies counts.
 *
 * <p>Spring Boot's own settings for this take the word of every private address, or of everybody: a caller on the
 * network of a clinic would be whoever it says. A host that sets them does not start; what Spring Boot turns on by
 * itself on Kubernetes is taken back.</p>
 *
 * @author Runtime SDK Team
 * @since 3.4.0
 */
final class TrustedProxies implements WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory>, Ordered {

    private static final Logger log = LoggerFactory.getLogger(TrustedProxies.class);

    private static final String SETTING = "brix.runtime-shell.trusted-proxies";
    /** Spring Boot's settings that have it install a valve or a filter for the forwarded headers. */
    private static final List<String> SPRING_BOOTS = List.of("server.forward-headers-strategy",
        "server.tomcat.remoteip.remote-ip-header", "server.tomcat.remoteip.protocol-header");

    /** What can be nothing but an address: {@link InetAddress#getByName} would look anything else up as a name. */
    private static final Pattern IPV4 = Pattern.compile("(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?!$)|$)){4}");
    private static final Pattern IPV6 = Pattern.compile("(?=[^:]*:)[0-9A-Fa-f:][0-9A-Fa-f:.]*");
    /** Not 0, which would be everybody. */
    private static final Pattern BITS = Pattern.compile("[1-9]\\d{0,2}");

    private final List<NetMask> proxies = new ArrayList<>();

    /**
     * Creates the customizer.
     *
     * @param proxies the addresses of the host's proxies, or ranges such as {@code 10.1.2.0/24}
     * @param environment the host's environment
     * @throws IllegalArgumentException when an entry is neither, or names everybody
     * @throws IllegalStateException when the host sets one of Spring Boot's own settings
     */
    TrustedProxies(List<String> proxies, Environment environment) {
        for (String setting : SPRING_BOOTS) {
            String value = environment.getProperty(setting);
            if (value != null && !value.isBlank() && !"none".equalsIgnoreCase(value.trim())) {
                throw new IllegalStateException(setting + "=" + value + " has the host take the word of proxies that it"
                    + " does not name for the address of a caller; leave it out and name them in " + SETTING);
            }
        }
        for (String proxy : proxies) {
            this.proxies.add(netMask(proxy.trim()));
        }
    }

    @Override
    public void customize(ConfigurableTomcatWebServerFactory factory) {
        if (factory instanceof TomcatWebServerFactory tomcat) {
            tomcat.getEngineValves().removeIf(RemoteIpValve.class::isInstance);
        }
        factory.addEngineValves(new ForwardedFor(proxies));
    }

    /**
     * Comes after Spring Boot's own customizer, which installs the valve for the forwarded headers.
     *
     * @return the lowest precedence
     */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    private static NetMask netMask(String proxy) {
        int slash = proxy.indexOf('/');
        Optional<InetAddress> address = address(slash < 0 ? proxy : proxy.substring(0, slash));
        if (address.isPresent()) {
            int all = address.get().getAddress().length * 8;
            String bits = slash < 0 ? String.valueOf(all) : proxy.substring(slash + 1);
            if (BITS.matcher(bits).matches() && Integer.parseInt(bits) <= all) {
                return new NetMask(address.get().getHostAddress() + "/" + bits);
            }
        }
        throw new IllegalArgumentException(SETTING + ": '" + proxy + "' is neither the IP address of a proxy nor a range"
            + " of addresses such as 10.1.2.0/24");
    }

    private static Optional<InetAddress> address(String text) {
        // Tomcat has no address for a caller that is gone already.
        if (text == null || !IPV4.matcher(text).matches() && !IPV6.matcher(text).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(InetAddress.getByName(text));
        } catch (UnknownHostException notAnAddress) {
            return Optional.empty();
        }
    }

    /**
     * Tomcat's valve, which takes whatever a proxy wrote for an address: one with a port, as some proxies write it,
     * would make every connection a caller of its own, and a name would be looked up. Here the proxy itself is the
     * caller then, as when it writes nothing.
     */
    private static final class ForwardedFor extends RemoteIpValve {

        private final List<NetMask> proxies;
        private final AtomicBoolean strangerLogged = new AtomicBoolean();
        private final AtomicBoolean unreadableLogged = new AtomicBoolean();

        ForwardedFor(List<NetMask> proxies) {
            this.proxies = proxies;
            // A list with a range is one of ranges for Tomcat, and any other a regular expression.
            setInternalProxies(String.join(",", proxies.stream().map(NetMask::toString).toList()));
        }

        @Override
        public void invoke(Request request, Response response) throws IOException, ServletException {
            // An asynchronous request that comes through here once more has its caller's address already.
            if (!request.isAsync() && takesTheWordFor(request)) {
                super.invoke(request, response);
            } else {
                getNext().invoke(request, response);
            }
        }

        /** Whether a proxy of the host sent the request, with addresses in its header if it sent the header. */
        private boolean takesTheWordFor(Request request) {
            String peer = request.getRemoteAddr();
            List<String> named = Collections.list(request.getHeaders(getRemoteIpHeader()));
            if (!trusted(peer)) {
                if (!named.isEmpty() && strangerLogged.compareAndSet(false, true)) {
                    log.warn("event=request.forwarded_for_ignored peer={}: a call named its caller in {}, but {} does not"
                        + " name the address it came from. If that is a proxy of this host, all its callers count as one"
                        + " until the setting names it. This is logged once.", peer, getRemoteIpHeader(), SETTING);
                }
                return false;
            }
            if (!named.isEmpty() && !readable(StringUtils.splitCommaSeparated(String.join(",", named)))) {
                if (unreadableLogged.compareAndSet(false, true)) {
                    log.warn("event=request.forwarded_for_unreadable proxy={}: the proxy names its callers in {} by"
                        + " something other than an IP address, so they all count as one. This is logged once.", peer,
                        getRemoteIpHeader());
                }
                return false;
            }
            return true;
        }

        /** Whether each name is an address, from the last one on to the first that is none of the host's proxies. */
        private boolean readable(String[] named) {
            for (int i = named.length - 1; i >= 0; i--) {
                if (address(named[i]).isEmpty()) {
                    return false;
                }
                if (!trusted(named[i])) {
                    return true;
                }
            }
            return true;
        }

        private boolean trusted(String text) {
            Optional<InetAddress> address = address(text);
            return address.isPresent() && proxies.stream().anyMatch(proxy -> proxy.matches(address.get()));
        }
    }
}
