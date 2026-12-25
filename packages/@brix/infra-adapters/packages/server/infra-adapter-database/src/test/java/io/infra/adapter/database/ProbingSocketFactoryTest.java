/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import jdk.net.ExtendedSocketOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** When the kernel checks that the database's machine is still there (waits and connections design §3.6, D393). */
class ProbingSocketFactoryTest {

    private static final InetAddress HERE = InetAddress.getLoopbackAddress();

    private final ProbingSocketFactory factory = new ProbingSocketFactory();

    @Test
    void aQuietConnectionIsGivenUpAfterThreeUnansweredProbes() throws IOException {
        try (ServerSocket database = new ServerSocket(0, 10, HERE)) {
            int port = database.getLocalPort();
            for (Socket socket : List.of(factory.createSocket(), factory.createSocket(HERE, port),
                    factory.createSocket(HERE, port, HERE, 0), factory.createSocket(HERE.getHostAddress(), port),
                    factory.createSocket(HERE.getHostAddress(), port, HERE, 0))) {
                try (socket) {
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPIDLE)).isEqualTo(10);
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPINTERVAL)).isEqualTo(5);
                    assertThat(socket.getOption(ExtendedSocketOptions.TCP_KEEPCOUNT)).isEqualTo(3);
                }
            }
        }
    }

    /** A call past its deadline is ended by closing its connection, whatever its thread is at (point 52e, D386). */
    @Test
    void aTlsConnectionOfWhichTheDatabaseTakesNoMoreIsClosedUnderTheThreadThatSends(@TempDir Path keys) throws Exception {
        SSLContext tls = tls(keys);
        ExecutorService threads = Executors.newCachedThreadPool();
        try (ServerSocket door = new ServerSocket(0, 1, HERE);
                Socket plain = factory.createSocket(HERE, door.getLocalPort());
                Socket accepted = door.accept()) {
            SSLSocket database = (SSLSocket) tls.getSocketFactory().createSocket(accepted, null, false);
            Future<?> greeted = threads.submit(ended(database::startHandshake));
            SSLSocket connection = (SSLSocket) tls.getSocketFactory()
                .createSocket(plain, HERE.getHostAddress(), door.getLocalPort(), true);
            connection.startHandshake();
            greeted.get(10, TimeUnit.SECONDS);
            Future<?> sent = threads.submit(ended(() -> connection.getOutputStream().write(new byte[32 << 20])));
            assertThatThrownBy(() -> sent.get(1, TimeUnit.SECONDS)).as("it is stuck")
                .isInstanceOf(TimeoutException.class);

            threads.submit(ended(connection::close)).get(5, TimeUnit.SECONDS);

            assertThatThrownBy(() -> sent.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(IOException.class);
        } finally {
            threads.shutdownNow();
        }
    }

    private interface Step {

        void run() throws IOException;
    }

    private static Callable<Void> ended(Step step) {
        return () -> {
            step.run();
            return null;
        };
    }

    /** Both ends' TLS, with a key made for this test by the JDK's keytool. */
    private static SSLContext tls(Path keys) throws Exception {
        String password = UUID.randomUUID().toString();
        Path file = keys.resolve("database.p12");
        Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
            "-genkeypair", "-alias", "database", "-dname", "CN=database", "-keyalg", "EC", "-validity", "2",
            "-storetype", "PKCS12", "-storepass", password, "-keystore", file.toString())
            .redirectErrorStream(true).start();
        String output = new String(keytool.getInputStream().readAllBytes());
        assertThat(keytool.waitFor(60, TimeUnit.SECONDS) && keytool.exitValue() == 0).as(output).isTrue();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(file)) {
            store.load(in, password.toCharArray());
        }
        KeyManagerFactory own = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        own.init(store, password.toCharArray());
        TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(own.getKeyManagers(), trusted.getTrustManagers(), null);
        return tls;
    }
}
