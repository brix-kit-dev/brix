/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.core;

import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.StreamSupport;

/**
 * A plugin class that shares state through locks, atomics, concurrent collections and thread locals, and streams
 * sequentially: allowed.
 */
public final class SharesStateSafely {

    private final AtomicLong counter = new AtomicLong();

    private final ConcurrentHashMap<String, Integer> totals = new ConcurrentHashMap<>();

    private final ReentrantLock lock = new ReentrantLock();

    private final ThreadLocal<String> current = ThreadLocal.withInitial(() -> "none");

    public long total() {
        totals.forEach((key, value) -> counter.addAndGet(value));
        totals.computeIfAbsent("first", key -> 1);
        return counter.addAndGet(totals.mappingCount());
    }

    public boolean locked() throws InterruptedException {
        if (!lock.tryLock(1, TimeUnit.SECONDS)) {
            return false;
        }
        try {
            counter.incrementAndGet();
            return true;
        } finally {
            lock.unlock();
        }
    }

    public List<String> sequential(List<String> names, Iterable<String> more) {
        boolean parallel = names.stream().isParallel();
        List<String> upper = names.stream().map(String::toUpperCase).sequential().toList();
        return parallel ? upper : StreamSupport.stream(more.spliterator(), false).toList();
    }

    public int[] sorted(int[] values) {
        int[] copy = values.clone();
        Arrays.sort(copy);
        return copy;
    }

    public Queue<String> queue() {
        return new ConcurrentLinkedQueue<>();
    }

    public String context() {
        return current.get() + ThreadLocalRandom.current().nextInt(10) + TimeUnit.SECONDS.toMillis(1)
            + Runtime.getRuntime().availableProcessors();
    }
}
