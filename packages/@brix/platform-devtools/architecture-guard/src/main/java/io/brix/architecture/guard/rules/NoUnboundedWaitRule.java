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

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A plugin waits for nothing without a time limit (root BRX-RS-RESILIENCE-001; waits and connections design §3.7, D392).
 * The runtime interrupts a handler at its deadline and takes its database connections back, but it cannot take the thread
 * back: a handler that waits in a {@code join()} or for a lock ignores the interrupt and keeps its thread until the host
 * is restarted. A plugin makes no threads of its own ({@link NoUnmanagedThreadsRule}), so it has nothing to wait for that
 * long: a handler returns its {@code CompletionStage}, and the runtime waits for it.
 *
 * <p>The rule refuses, in every class the module's test imports, calling or referencing the JDK's methods that wait
 * without a time limit, by the names {@link #WAITS} lists, on every class assignable to the type that declares them. The
 * method beside each that takes a limit passes, and so do the ones that do not wait, such as {@code tryLock()} and
 * {@code getNow}. {@code Thread.join} is not in the list, because {@link NoUnmanagedThreadsRule} refuses it.</p>
 *
 * <p>The rule is a static gate, as that one is. It does not see a {@code synchronized} block, whose waiting no interrupt
 * ends either, nor how long a limit is: {@code wait(0)} waits for ever.</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoUnboundedWaitRule {

    /** By the type that declares them: the methods that wait without a time limit, with their parameters' types. */
    static final Map<String, Set<String>> WAITS = Map.ofEntries(
        Map.entry("java.lang.Object", Set.of("wait()")),
        Map.entry("java.util.concurrent.Future", Set.of("get()")),
        Map.entry("java.util.concurrent.CompletableFuture", Set.of("join()")),
        Map.entry("java.util.concurrent.CountDownLatch", Set.of("await()")),
        Map.entry("java.util.concurrent.CyclicBarrier", Set.of("await()")),
        Map.entry("java.util.concurrent.Phaser",
            Set.of("arriveAndAwaitAdvance()", "awaitAdvance(int)", "awaitAdvanceInterruptibly(int)")),
        Map.entry("java.util.concurrent.Semaphore", Set.of("acquire()", "acquire(int)", "acquireUninterruptibly()",
            "acquireUninterruptibly(int)")),
        Map.entry("java.util.concurrent.Exchanger", Set.of("exchange(java.lang.Object)")),
        Map.entry("java.util.concurrent.BlockingQueue", Set.of("take()", "put(java.lang.Object)")),
        Map.entry("java.util.concurrent.BlockingDeque", Set.of("takeFirst()", "takeLast()", "putFirst(java.lang.Object)",
            "putLast(java.lang.Object)")),
        Map.entry("java.util.concurrent.TransferQueue", Set.of("transfer(java.lang.Object)")),
        Map.entry("java.util.concurrent.locks.Lock", Set.of("lock()", "lockInterruptibly()")),
        Map.entry("java.util.concurrent.locks.Condition", Set.of("await()", "awaitUninterruptibly()")),
        Map.entry("java.util.concurrent.locks.StampedLock", Set.of("readLock()", "readLockInterruptibly()", "writeLock()",
            "writeLockInterruptibly()")),
        Map.entry("java.util.concurrent.locks.LockSupport", Set.of("park()", "park(java.lang.Object)")));

    private NoUnboundedWaitRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses the JDK's methods that wait without a time limit, called or referenced, in every class.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule rule() {
        return classes()
                .should(new WaitWithALimit())
                .because("root RESILIENCE-001: a call ends at its deadline, and no interrupt gets a thread back that waits "
                        + "in join() or for a lock. Return the CompletionStage, and the runtime waits for it. Where a "
                        + "plugin has to wait itself, it does so with a time limit: get(timeout, unit), "
                        + "await(timeout, unit), tryAcquire(timeout, unit), tryLock(timeout, unit), poll(timeout, unit), "
                        + "offer(element, timeout, unit) or wait(millis)");
    }

    /** Whether a method waits without a time limit, judged by its signature and by what its owner is assignable to. */
    static boolean waits(JavaClass owner, String signature) {
        return WAITS.entrySet().stream()
                .anyMatch(type -> type.getValue().contains(signature) && owner.isAssignableTo(type.getKey()));
    }

    private static String signature(JavaCodeUnitAccess<?> access) {
        return access.getName() + access.getTarget().getRawParameterTypes().stream()
                .map(JavaClass::getName)
                .collect(Collectors.joining(", ", "(", ")"));
    }

    private static final class WaitWithALimit extends ArchCondition<JavaClass> {

        WaitWithALimit() {
            super("wait for nothing without a time limit");
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            List<JavaCodeUnitAccess<?>> methods = new ArrayList<>(type.getMethodCallsFromSelf());
            methods.addAll(type.getMethodReferencesFromSelf());
            for (JavaCodeUnitAccess<?> access : methods) {
                if (waits(access.getTargetOwner(), signature(access))) {
                    events.add(SimpleConditionEvent.violated(type, access.getDescription()));
                }
            }
        }
    }
}
