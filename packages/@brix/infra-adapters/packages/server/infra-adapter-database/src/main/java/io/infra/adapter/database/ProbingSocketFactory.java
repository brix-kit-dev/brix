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
package io.infra.adapter.database;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketOption;
import java.util.Map;

import javax.net.SocketFactory;

import jdk.net.ExtendedSocketOptions;

/**
 * Makes the sockets on which this host waits for PostgreSQL, so that they notice within half a minute that nobody is there
 * any more: the machine is gone, or the network between the two. The database notices a lost host in the same way and after
 * the same time ({@link LostHostDetection}).
 *
 * <p>The driver makes one by its name and turns the kernel's probes on ({@link SilentDatabaseDetection}). With Linux's own
 * settings the first is sent after two hours. Here a connection that has been quiet for 10 seconds is probed, and given up
 * when three probes, 5 seconds apart, stay unanswered. The kernel of the database's machine answers them however long a
 * statement takes, so they end no migration that is still at work.</p>
 *
 * <p>Closing one of them takes a second at most. Java closes a TLS connection only after what a thread is sending on it, and
 * waits for ever when the database reads nothing any more, unless the socket says how long. The host ends what a call past
 * its deadline is at by closing its connection (D386).</p>
 */
public final class ProbingSocketFactory extends SocketFactory {

    private static final Map<SocketOption<Integer>, Integer> PROBES = Map.of(
        ExtendedSocketOptions.TCP_KEEPIDLE, 10,
        ExtendedSocketOptions.TCP_KEEPINTERVAL, 5,
        ExtendedSocketOptions.TCP_KEEPCOUNT, 3);

    private static final int CLOSES_WITHIN_SECONDS = 1;

    private final SocketFactory sockets = SocketFactory.getDefault();

    @Override
    public Socket createSocket() throws IOException {
        return prepared(sockets.createSocket());
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return prepared(sockets.createSocket(host, port));
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return prepared(sockets.createSocket(host, port, localHost, localPort));
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return prepared(sockets.createSocket(host, port));
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort) throws IOException {
        return prepared(sockets.createSocket(host, port, localHost, localPort));
    }

    /** Leaves the times of the probes as they are where the system cannot set them for one socket. */
    private static Socket prepared(Socket socket) throws IOException {
        socket.setSoLinger(true, CLOSES_WITHIN_SECONDS);
        for (Map.Entry<SocketOption<Integer>, Integer> probe : PROBES.entrySet()) {
            if (socket.supportedOptions().contains(probe.getKey())) {
                socket.setOption(probe.getKey(), probe.getValue());
            }
        }
        return socket;
    }
}
