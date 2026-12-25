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
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

/**
 * A real PostgreSQL behind a network that can swallow everything: from then on nothing is answered and nothing is
 * closed, as when the database's process stands still or a link breaks without a word. A connection that was open when it
 * fell silent stays silent for good; whoever connects meanwhile is answered once the database answers again.
 */
public final class SilentDatabase implements AutoCloseable {

    /** A session that asks this is never answered again, while the database answers everybody else. */
    public static final String HANGS = "SELECT 'this session hangs'";
    /**
     * Nothing more is read of a session that asks this, so what is too long for the network's buffers is never sent. It
     * does not see either that the host has gone, and keeps its locks until {@link #endWhatTakesNoMore}.
     */
    public static final String TAKES_NO_MORE = "SELECT 'this session takes no more'";

    private final URI database;
    private final ServerSocket door;
    private final Set<Link> links = ConcurrentHashMap.newKeySet();
    private boolean silent;

    /**
     * Stands between the host and the database of this URL.
     *
     * @param jdbcUrl the database's JDBC URL
     * @throws IOException when there is no port to be had
     */
    public SilentDatabase(String jdbcUrl) throws IOException {
        this.database = URI.create(jdbcUrl.substring("jdbc:".length()));
        this.door = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        run("silent-database-door", this::accept);
    }

    /**
     * Returns the URL that leads through here.
     *
     * @param settings more settings of the driver, such as {@code socketTimeout=2}
     * @return the JDBC URL
     */
    public String url(String... settings) {
        String query = database.getRawQuery() == null ? "" : database.getRawQuery() + "&";
        return "jdbc:postgresql://127.0.0.1:" + door.getLocalPort() + database.getRawPath() + "?" + query
            + String.join("&", settings);
    }

    /** Answers nobody any more. */
    public synchronized void fallSilent() {
        silent = true;
        links.forEach(link -> link.silent = true);
    }

    /** Answers those who connected since it fell silent, and those who connect from now on. */
    public synchronized void answerAgain() {
        silent = false;
        notifyAll();
    }

    /** Ends the sessions that take no more, as an operator does or a restart. */
    public void endWhatTakesNoMore() {
        links.stream().filter(link -> link.takesNoMore).forEach(Link::close);
    }

    @Override
    public void close() throws IOException {
        door.close();
        links.forEach(Link::close);
        answerAgain();
    }

    private void accept() {
        try {
            while (true) {
                Socket host = door.accept();
                Link link = new Link(host, new Socket(database.getHost(), database.getPort()));
                links.add(link);
                run("silent-database-question", () -> {
                    awaitAnswers();
                    link.pass(link.host, link.database);
                });
                run("silent-database-answer", () -> link.pass(link.database, link.host));
            }
        } catch (IOException closed) {
            // The test is over.
        }
    }

    private synchronized void awaitAnswers() {
        try {
            while (silent) {
                wait();
            }
        } catch (InterruptedException nobodyDoes) {
            Thread.currentThread().interrupt();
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
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile boolean silent;
        private volatile boolean takesNoMore;

        Link(Socket host, Socket database) {
            this.host = host;
            this.database = database;
        }

        void pass(Socket from, Socket to) {
            byte[] bytes = new byte[8192];
            try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                for (int read = in.read(bytes); read >= 0; read = in.read(bytes)) {
                    String asked = from == host ? new String(bytes, 0, read, StandardCharsets.ISO_8859_1) : "";
                    silent |= asked.contains(HANGS);
                    if (asked.contains(TAKES_NO_MORE)) {
                        takesNoMore = true;
                        closed.await();
                    }
                    if (!silent) {
                        out.write(bytes, 0, read);
                    }
                }
            } catch (IOException gone) {
                // One of the two is gone.
            } catch (InterruptedException nobodyDoes) {
                Thread.currentThread().interrupt();
            } finally {
                close();
            }
        }

        void close() {
            closed.countDown();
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
