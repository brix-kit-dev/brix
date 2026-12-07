/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturethreads.core;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * A plugin class that reads, interrupts and waits on the thread it runs on, with every member of {@code Thread} the
 * rule lets through that the JDK the tests compile on has: allowed. Waiting makes no resource.
 */
public final class UsesTheCurrentThread {

    public String describe() {
        Thread thread = Thread.currentThread();
        return thread.getName() + thread.getId() + thread.isDaemon() + thread.getPriority() + thread.getState()
            + thread.isAlive() + thread.isInterrupted() + Thread.holdsLock(this) + thread.toString();
    }

    public void pause(CountDownLatch latch) {
        try {
            Thread.sleep(1);
            TimeUnit.MILLISECONDS.sleep(1);
            latch.await(1, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        Thread.onSpinWait();
        Thread.yield();
        LockSupport.parkNanos(1);
    }

    public boolean clearInterruption() {
        return Thread.interrupted();
    }

    public synchronized void waitOnThis() throws InterruptedException {
        wait(1);
    }
}
