/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;

import jdk.net.ExtendedSocketOptions;
import org.junit.jupiter.api.Test;

/** When the kernel checks that the database's machine is still there (waits and connections design §3.6, D393). */
class ProbingSocketFactoryTest {

    @Test
    void aQuietConnectionIsGivenUpAfterThreeUnansweredProbes() throws IOException {
        ProbingSocketFactory factory = new ProbingSocketFactory();
        InetAddress here = InetAddress.getLoopbackAddress();
        try (ServerSocket database = new ServerSocket(0, 10, here)) {
            int port = database.getLocalPort();
            for (Socket socket : List.of(factory.createSocket(), factory.createSocket(here, port),
                    factory.createSocket(here, port, here, 0), factory.createSocket(here.getHostAddress(), port),
                    factory.createSocket(here.getHostAddress(), port, here, 0))) {
                try (socket) {
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPIDLE)).isEqualTo(10);
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPINTERVAL)).isEqualTo(5);
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPCOUNT)).isEqualTo(3);
                }
            }
        }
    }
}
