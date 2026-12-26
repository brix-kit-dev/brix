/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;

/**
 * How many messages this host handles at once, and whose turn it is when a place gets free (waits and connections design
 * §3.2, D395; root BRX-RS-RESILIENCE-003). A message has its place before its deadline begins, so waiting for one costs
 * it neither time nor an attempt.
 *
 * <ul>
 *   <li>Of the connections that work may begin with, the messages of one plugin have at most a quarter and those of the
 *   host at most half, so requests find connections however many messages there are.</li>
 *   <li>At most half of a plugin's places, and of the host's, go to messages that have failed before. A few of them that
 *   time out together leave room for the others.</li>
 *   <li>A place that gets free goes to the plugin that has the fewest, and in the plugin to the subscription that has the
 *   fewest; among those that have as many, to the one that was given one longest ago. Messages that have failed before are
 *   counted apart. So slow messages do not hold up the quick ones of another plugin or subscription: at the latest when
 *   one delivery is over it has a place too, and from then on it keeps one as long as it has messages. That holds while no
 *   more plugins than the host has places, and no more subscriptions than a plugin has, have messages at a time. Beyond
 *   that, and with a pool so small that a plugin has a single place, they take turns message by message.</li>
 * </ul>
 */
public final class DeliveryPlaces {

    /** The connections that work may begin with in the host's pool as it is by default: 20 less those kept for more. */
    private static final int BY_DEFAULT = 17;

    private static final Comparator<Share> NEXT_FIRST =
        Comparator.comparingInt((Share each) -> each.taken).thenComparingLong(each -> each.last);

    private final IntSupplier connections;
    // This object's monitor guards everything below. It is taken before a line's own, never after it.
    private final Map<String, Plugin> plugins = new HashMap<>();
    /** Two for each plugin, the first to come first. */
    private final List<Round> rounds = new ArrayList<>();
    /** How many places have been given out so far. */
    private long given;
    private boolean closed;
    private int taken;
    private int takenAgain;
    private int ofHost;
    private int ofPlugin;

    /**
     * Creates the places of a host.
     *
     * @param connections how many of the pool's connections work may begin with, 0 when nobody knows; asked when the
     *     first subscription begins
     */
    public DeliveryPlaces(IntSupplier connections) {
        this.connections = Objects.requireNonNull(connections, "connections must not be null");
    }

    /** What has messages to deliver: a subscription's window, or an operator's replay. */
    interface Line {

        /**
         * Takes out the message that is next. Called while the places are given out, so it returns at once.
         *
         * @param again whether to take one that has failed before, or one that has not been tried yet
         * @return its delivery, or {@code null} when there is none now
         */
        Delivery next(boolean again);
    }

    /** The delivery of one message. */
    interface Delivery {

        /**
         * Begins, on another thread than the caller's.
         *
         * @param place its place, which it gives back when it is over
         */
        void begin(Place place);
    }

    /**
     * How many messages a host handles at once.
     *
     * @param connections how many of the pool's connections work may begin with, 0 when nobody knows
     * @return its places
     */
    public static int ofHost(int connections) {
        return Math.max(1, known(connections) / 2);
    }

    private static int known(int connections) {
        return connections > 0 ? connections : BY_DEFAULT;
    }

    /**
     * Takes a line in. It goes before those that have had a place, since it has not, and behind those that wait for their
     * first one already.
     *
     * @param pluginId the plugin whose messages it has
     * @param line the line
     */
    synchronized void join(String pluginId, Line line) {
        if (ofHost == 0) {
            int all = connections.getAsInt();
            ofHost = ofHost(all);
            ofPlugin = Math.max(1, known(all) / 4);
        }
        Plugin plugin = plugins.computeIfAbsent(pluginId, id -> {
            Plugin added = new Plugin();
            rounds.add(added.untried);
            rounds.add(added.failed);
            return added;
        });
        plugin.untried.members.add(new Member(line));
        plugin.failed.members.add(new Member(line));
    }

    /** The line gets no more places; those it has it still gives back. */
    synchronized void leave(Line line) {
        rounds.forEach(round -> round.members.removeIf(member -> member.line == line));
    }

    /** Nobody gets a place any more, for the host stops. What has one ends, and gives it back. */
    synchronized void close() {
        closed = true;
        rounds.stream().flatMap(round -> round.members.stream()).map(member -> member.line)
            .filter(Waiting.class::isInstance).map(Waiting.class::cast).forEach(Waiting::withdraw);
    }

    /** Gives the free places to whoever has something to deliver. A line that has got something new calls this. */
    void giveOut() {
        List<Place> now = new ArrayList<>();
        synchronized (this) {
            for (Place place = next(); place != null; place = next()) {
                now.add(place);
            }
        }
        now.forEach(place -> place.delivery.begin(place));
    }

    /**
     * Waits for a place, for a delivery that runs on the caller's thread, as one that an operator asked for does.
     *
     * @param pluginId the plugin that gets the message
     * @param atMost how long to wait
     * @return the place, or {@code null} when none was free in that time or the host stops
     * @throws InterruptedException when the thread is interrupted while it waits
     */
    Place await(String pluginId, Duration atMost) throws InterruptedException {
        Waiting waiting = new Waiting();
        synchronized (this) {
            join(pluginId, waiting);
            if (closed) {
                waiting.withdraw();
            }
        }
        try {
            giveOut();
            return waiting.place.get(atMost.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            return waiting.withdraw();
        } catch (InterruptedException interrupted) {
            Place came = waiting.withdraw();
            if (came != null) {
                came.giveBack();
            }
            throw interrupted;
        } catch (ExecutionException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            leave(waiting);
        }
    }

    /** The next place that somebody takes, or {@code null} when all are taken or nobody has anything to deliver. */
    private Place next() {
        if (closed || taken >= ofHost) {
            return null;
        }
        for (Round round : inTurn(rounds)) {
            if (round.plugin.taken >= ofPlugin
                    || round.again && (takenAgain >= half(ofHost) || round.taken >= half(ofPlugin))) {
                continue;
            }
            for (Member member : inTurn(round.members)) {
                Delivery delivery = member.line.next(round.again);
                if (delivery != null) {
                    return new Place(round, member, delivery);
                }
            }
        }
        return null;
    }

    private static <S extends Share> List<S> inTurn(List<S> shares) {
        return shares.stream().sorted(NEXT_FIRST).toList();
    }

    private static int half(int places) {
        return Math.max(1, places / 2);
    }

    /** What the messages of one plugin have. */
    private static final class Plugin {

        private final Round untried = new Round(this, false);
        private final Round failed = new Round(this, true);
        private int taken;
    }

    /** One of those among whom the places go round. */
    private abstract static class Share {

        /** The places it has now. */
        int taken;
        /** Which of all the places given out was its last one, 0 when it has not had any. */
        long last;
    }

    /** The lines of one plugin, for one of the two kinds of messages. */
    private static final class Round extends Share {

        private final Plugin plugin;
        private final boolean again;
        /** The first to come first. */
        private final List<Member> members = new ArrayList<>();

        Round(Plugin plugin, boolean again) {
            this.plugin = plugin;
            this.again = again;
        }
    }

    /** A line, for one of the two kinds of messages. */
    private static final class Member extends Share {

        private final Line line;

        Member(Line line) {
            this.line = line;
        }
    }

    /** The place of one delivery, from before it begins until it is over or its thread was given up. */
    final class Place {

        private final Round round;
        private final Member member;
        private final Delivery delivery;
        private boolean free;

        /** Called with the monitor held. */
        private Place(Round round, Member member, Delivery delivery) {
            this.round = round;
            this.member = member;
            this.delivery = delivery;
            count(1);
            given++;
            round.last = given;
            member.last = given;
        }

        /** Gives the place back, once, to whoever is next. */
        void giveBack() {
            synchronized (DeliveryPlaces.this) {
                if (free) {
                    return;
                }
                free = true;
                count(-1);
            }
            giveOut();
        }

        private void count(int change) {
            taken += change;
            round.plugin.taken += change;
            round.taken += change;
            member.taken += change;
            if (round.again) {
                takenAgain += change;
            }
        }
    }

    /** Somebody who waits for one place. */
    private static final class Waiting implements Line, Delivery {

        private final CompletableFuture<Place> place = new CompletableFuture<>();
        private boolean asked;

        /** Waits no longer: a place that comes now goes back. Returns the one that has come already, if one has. */
        Place withdraw() {
            return place.complete(null) ? null : place.join();
        }

        @Override
        public Delivery next(boolean again) {
            if (again || asked) {
                return null;
            }
            asked = true;
            return this;
        }

        @Override
        public void begin(Place given) {
            if (!place.complete(given)) {
                given.giveBack();
            }
        }
    }
}
