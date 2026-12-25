/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.database.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A real PostgreSQL behind a network that can swallow everything: from then on nothing is answered and nothing is
 * closed, as when the database's process stands still or a link breaks without a word. A connection that was open
 * meanwhile stays silent for good.
 */
final class SilentDatabase implements AutoCloseable {

    private final URI database;
    private final ServerSocket door;
    private final Set<Link> links = ConcurrentHashMap.newKeySet();
    private boolean silent;

    /** Stands between the host and the database of this URL. */
    SilentDatabase(String jdbcUrl) throws IOException {
        this.database = URI.create(jdbcUrl.substring("jdbc:".length()));
        this.door = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        run("silent-database-door", this::accept);
    }

    /** The URL that leads through here, with more settings such as {@code socketTimeout=2}. */
    String url(String... settings) {
        String query = database.getRawQuery() == null ? "" : database.getRawQuery() + "&";
        return "jdbc:postgresql://127.0.0.1:" + door.getLocalPort() + database.getRawPath() + "?" + query
            + String.join("&", settings);
    }

    synchronized void fallSilent() {
        silent = true;
        links.forEach(link -> link.silent = true);
    }

    /** Answers those who connect from now on. */
    synchronized void answerAgain() {
        silent = false;
    }

    @Override
    public void close() throws IOException {
        door.close();
        links.forEach(Link::close);
    }

    private void accept() {
        try {
            while (true) {
                Socket host = door.accept();
                Link link = new Link(host, new Socket(database.getHost(), database.getPort()));
                synchronized (this) {
                    link.silent = silent;
                    links.add(link);
                }
                run("silent-database-question", () -> link.pass(link.host, link.database));
                run("silent-database-answer", () -> link.pass(link.database, link.host));
            }
        } catch (IOException closed) {
            // The test is over.
        }
    }

    private static void run(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        thread.start();
    }

    /** One connection of the host's, and the one to the database it is passed on. */
    private static final class Link {

        private final Socket host;
        private final Socket database;
        private volatile boolean silent;

        Link(Socket host, Socket database) {
            this.host = host;
            this.database = database;
        }

        void pass(Socket from, Socket to) {
            byte[] bytes = new byte[8192];
            try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                for (int read = in.read(bytes); read >= 0; read = in.read(bytes)) {
                    if (!silent) {
                        out.write(bytes, 0, read);
                    }
                }
            } catch (IOException closed) {
                // One of the two is gone.
            } finally {
                close();
            }
        }

        void close() {
            for (Socket socket : new Socket[] {host, database}) {
                try {
                    socket.close();
                } catch (IOException closedBefore) {
                    // Nothing is left to close.
                }
            }
        }
    }
}
