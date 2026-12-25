/*
 * Copyright 2026 Brix Authors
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
package io.brix.architecture.guard.rules;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.BlockingDeque;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Exchanger;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Phaser;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TransferQueue;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.locks.StampedLock;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Proves that the rule refuses each of the JDK's methods that wait without a time limit, by the names the JDK really
 * has, and lets the ones with a limit and the ones that do not wait through.
 */
class NoUnboundedWaitRuleTest {

    @Test
    @DisplayName("Every wait without a time limit that the rule lists fails, and the JDK has each of them")
    void everyListedWaitFails() throws ClassNotFoundException {
        Set<String> listed = new TreeSet<>();
        for (Map.Entry<String, Set<String>> waits : NoUnboundedWaitRule.WAITS.entrySet()) {
            waits.getValue().forEach(signature -> listed.add(waits.getKey() + "." + signature));
            Set<String> declared = Arrays.stream(Class.forName(waits.getKey()).getMethods())
                .map(method -> method.getName() + Arrays.stream(method.getParameterTypes()).map(Class::getName)
                    .collect(Collectors.joining(", ", "(", ")")))
                .collect(Collectors.toSet());
            assertTrue(declared.containsAll(waits.getValue()), waits.getKey());
        }

        String refused = failure(WaitsForEver.class).getMessage();

        for (String wait : listed) {
            assertTrue(refused.contains("calls method <" + wait + ">"), wait + " in " + refused);
        }
        assertEquals(listed.size(), refused.split("calls method <", -1).length - 1, refused);
    }

    @Test
    @DisplayName("A reference to such a method fails, and so does the method of a class that inherits it")
    void referencesAndSubclassesFail() {
        String refused = failure(ReferencesWaits.class).getMessage();
        assertTrue(refused.contains("references method <java.util.concurrent.CompletableFuture.join()>"), refused);
        assertTrue(refused.contains("references method <java.util.concurrent.LinkedBlockingQueue.take()>"), refused);

        refused = failure(WaitsForItsOwn.class).getMessage();
        assertTrue(refused.contains("calls method <" + Answer.class.getName() + ".join()>"), refused);
        assertTrue(refused.contains("ReentrantReadWriteLock$WriteLock.lock()>"), refused);
    }

    @Test
    @DisplayName("Waits with a time limit pass, and so do what does not wait, a returned stage and a synchronized "
        + "method")
    void boundedWaitsPass() {
        assertDoesNotThrow(() -> NoUnboundedWaitRule.rule().check(
            new ClassFileImporter().importClasses(WaitsWithALimit.class, Answer.class)));
        assertDoesNotThrow(() -> NoUnboundedWaitRule.rule().check(
            new ClassFileImporter().importPackages("io.brix.samples.fixturethreads.core")));
    }

    @Test
    @DisplayName("The rule says why and what to use instead")
    void failureNamesTheRootClauseAndTheWayInstead() {
        String message = failure(ReferencesWaits.class).getMessage();

        assertTrue(message.contains("root RESILIENCE-001"), message);
        assertTrue(message.contains("Return the CompletionStage"), message);
        assertTrue(message.contains("get(timeout, unit)"), message);
    }

    private static AssertionError failure(Class<?> violating) {
        AssertionError error = assertThrows(AssertionError.class, () -> NoUnboundedWaitRule.rule().check(
            new ClassFileImporter().importClasses(violating)), violating.getName());
        assertTrue(error.getMessage().contains(violating.getName()), error.getMessage());
        return error;
    }

    /** Waits in every way the rule lists: forbidden. */
    private static final class WaitsForEver {

        void futures(Future<String> future, CompletableFuture<String> stage) throws Exception {
            future.get();
            stage.join();
        }

        void counters(CountDownLatch latch, CyclicBarrier barrier, Phaser phaser, Semaphore permits,
                Exchanger<String> exchanger) throws Exception {
            latch.await();
            barrier.await();
            phaser.arriveAndAwaitAdvance();
            phaser.awaitAdvance(1);
            phaser.awaitAdvanceInterruptibly(1);
            permits.acquire();
            permits.acquire(2);
            permits.acquireUninterruptibly();
            permits.acquireUninterruptibly(2);
            exchanger.exchange("mine");
        }

        void queues(BlockingQueue<String> queue, BlockingDeque<String> deque, TransferQueue<String> transfers)
                throws InterruptedException {
            queue.take();
            queue.put("last");
            deque.takeFirst();
            deque.takeLast();
            deque.putFirst("first");
            deque.putLast("last");
            transfers.transfer("handed over");
        }

        void locks(Lock lock, Condition condition, StampedLock stamped) throws InterruptedException {
            lock.lock();
            lock.lockInterruptibly();
            condition.await();
            condition.awaitUninterruptibly();
            stamped.readLock();
            stamped.readLockInterruptibly();
            stamped.writeLock();
            stamped.writeLockInterruptibly();
            LockSupport.park();
            LockSupport.park(this);
        }

        synchronized void onThis() throws InterruptedException {
            wait();
        }
    }

    /** Hands such methods out: forbidden. */
    private static final class ReferencesWaits {

        Supplier<String> result(CompletableFuture<String> stage) {
            return stage::join;
        }

        Callable<String> next(LinkedBlockingQueue<String> queue) {
            return queue::take;
        }
    }

    /** A future of the module's own. */
    private static final class Answer extends CompletableFuture<String> {
    }

    /** Waits for a future of its own class and for a lock by its class: forbidden. */
    private static final class WaitsForItsOwn {

        String result(Answer answer, ReentrantReadWriteLock lock) {
            lock.writeLock().lock();
            return answer.join();
        }
    }

    /** Waits with a time limit, or not at all: allowed. */
    private static final class WaitsWithALimit {

        String futures(CompletableFuture<String> stage) throws Exception {
            return stage.isDone() ? stage.getNow("none") : stage.get(1, TimeUnit.SECONDS);
        }

        CompletionStage<String> returned(CompletionStage<String> stage) {
            return stage.thenApply(String::trim);
        }

        boolean counters(CountDownLatch latch, CyclicBarrier barrier, Phaser phaser, Semaphore permits,
                Exchanger<String> exchanger) throws Exception {
            barrier.await(1, TimeUnit.SECONDS);
            phaser.awaitAdvanceInterruptibly(1, 1, TimeUnit.SECONDS);
            exchanger.exchange("mine", 1, TimeUnit.SECONDS);
            return latch.await(1, TimeUnit.SECONDS) && permits.tryAcquire() && permits.tryAcquire(1, TimeUnit.SECONDS);
        }

        boolean queues(BlockingQueue<String> queue, BlockingDeque<String> deque, TransferQueue<String> transfers)
                throws InterruptedException {
            return queue.poll() == null && queue.poll(1, TimeUnit.SECONDS) == null
                && queue.offer("last", 1, TimeUnit.SECONDS) && deque.pollFirst(1, TimeUnit.SECONDS) == null
                && transfers.tryTransfer("handed over", 1, TimeUnit.SECONDS);
        }

        boolean locks(ReentrantReadWriteLock lock, Condition condition, StampedLock stamped)
                throws InterruptedException {
            LockSupport.parkNanos(1);
            condition.awaitNanos(1);
            condition.awaitUntil(new Date());
            return lock.readLock().tryLock() && lock.writeLock().tryLock(1, TimeUnit.SECONDS)
                && stamped.tryReadLock(1, TimeUnit.SECONDS) != 0;
        }

        synchronized void onThis() throws InterruptedException {
            wait(1);
        }
    }
}
