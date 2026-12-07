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

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.PackageMatchers;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A plugin runs on the runtime's threads only (root BRX-RS A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029,
 * MANIFEST-030): a task is declared under {@code tasks.provides} in its manifest and implements {@code ManagedTask},
 * and the runtime runs it by the manifest's trigger, deadline, concurrency and retries; a handler returns a
 * {@code CompletionStage}, and work for later goes out through the Outbox as an event or a command. A thread, pool,
 * timer, scheduler or process the plugin made itself would run past the runtime's quotas and past its stop, which
 * releases a plugin's resources in the reverse order of their creation (root RESILIENCE-003, BOOT-012).
 *
 * <p>The rule refuses, in every class the module's test imports, whatever its package:</p>
 * <ul>
 *   <li>the JDK's threads: creating a {@code Thread} or a class assignable to it, called, referenced or as a
 *   subclass's {@code super(...)}; any member of {@code Thread} but the ones that read, interrupt or wait on a thread,
 *   which the rule lists. A member the JDK adds later is refused until it is listed. {@code Thread.Builder} and its
 *   kinds, {@code ThreadGroup};</li>
 *   <li>pools and handing work over: {@code Executor}, {@code Executors}, {@code ThreadFactory}, {@code ForkJoinTask},
 *   {@code ForkJoinWorkerThread}, {@code CompletionService}, {@code RejectedExecutionHandler},
 *   {@code SubmissionPublisher}, {@code StructuredTaskScope}, and every class assignable to one of them, the module's
 *   own and a library's included;</li>
 *   <li>what runs on the JDK's common pool or its timer thread: the members of a {@code CompletionStage} whose names
 *   end in {@code Async}, with an executor or without, {@code delayedExecutor}, {@code defaultExecutor},
 *   {@code orTimeout} and {@code completeOnTimeout}; {@code parallelStream} of a collection, {@code parallel} of a
 *   stream, the parallel members of {@code Arrays}, and the bulk operations of {@code ConcurrentHashMap} that take a
 *   parallelism threshold;</li>
 *   <li>the JDK's other types with threads of their own: {@code java.util.Timer}, {@code TimerTask},
 *   {@code javax.swing.Timer}, {@code javax.management.timer}, {@code Cleaner}, {@code AsynchronousFileChannel},
 *   {@code AsynchronousChannelGroup}, and {@code WatchService} and {@code FileSystem.newWatchService}, which starts
 *   one;</li>
 *   <li>processes and shutdown hooks: {@code ProcessBuilder}, {@code Process}, {@code ProcessHandle}, and
 *   {@code exec}, {@code addShutdownHook} and {@code removeShutdownHook} of {@code Runtime};</li>
 *   <li>Spring's scheduling and tasks ({@code @Scheduled}, {@code @Async}, {@code @EnableScheduling},
 *   {@code @EnableAsync}, {@code TaskScheduler}, {@code TaskExecutor} and the rest of their packages), Spring Boot's
 *   task builders and properties, and {@code FutureUtils};</li>
 *   <li>schedulers: Quartz, ShedLock, JobRunr, db-scheduler, XXL-JOB, ElasticJob, PowerJob;</li>
 *   <li>libraries with threads of their own: Reactor, RxJava, Kotlin's coroutines, Vert.x, Akka, Pekko, Guava's
 *   {@code util.concurrent}, Tomcat's thread pools, Hutool's threads and cron, and the types the rule lists of
 *   commons-lang3, Resilience4j and Micrometer. A package is refused whole. The list is closed: a library it does not
 *   name passes, unless a type of it is assignable to one of the JDK's types above;</li>
 *   <li>the L2A's deprecated {@code SchedulingCapability} and {@code ScheduledTaskHandle}, and {@code getScheduling()}
 *   of {@code RuntimeContext}, {@code Host}, {@code AbstractModule} and their subtypes.</li>
 * </ul>
 *
 * <p>Waiting passes ({@code Thread.sleep}, {@code TimeUnit}, {@code CountDownLatch}, {@code get} and {@code join} of a
 * future): it makes no resource. So do locks, atomics, the sequential operations of concurrent collections,
 * {@code ThreadLocal} and composing a {@code CompletionStage} without {@code Async}.</p>
 *
 * <p>The rule is a static gate (D219): it sees what the bytecode names. A stream made parallel by an argument, as in
 * {@code StreamSupport.stream(spliterator, true)}, passes it, and so does a JDK class that starts a thread inside
 * without naming one in its signature, unless the rule lists it. An author who means to get around it can, as with
 * {@link NoReflectionRule}. The other half of A-24, tests that the runtime releases a plugin's threads, timers and
 * subscriptions in reverse order when the plugin stops or fails to start (root BOOT-012), is the runtime's. A nested
 * type counts as its outer type in the lists.</p>
 *
 * @author Brix Architecture Team
 * @since 3.3.0
 */
public final class NoUnmanagedThreadsRule {

    /**
     * The JDK's types that make threads, pools or timers, take work to run on them, or start or reach processes. Every
     * class assignable to one of them is refused with it.
     */
    static final Set<String> JDK_TYPES = Set.of(
        "java.lang.ThreadGroup", "java.lang.ProcessBuilder", "java.lang.Process", "java.lang.ProcessHandle",
        "java.lang.ref.Cleaner", "java.util.Timer", "java.util.TimerTask", "javax.swing.Timer",
        "java.util.concurrent.Executor", "java.util.concurrent.Executors", "java.util.concurrent.ThreadFactory",
        "java.util.concurrent.ForkJoinTask", "java.util.concurrent.ForkJoinWorkerThread",
        "java.util.concurrent.CompletionService", "java.util.concurrent.RejectedExecutionHandler",
        "java.util.concurrent.SubmissionPublisher", "java.util.concurrent.StructuredTaskScope",
        "java.nio.channels.AsynchronousFileChannel", "java.nio.channels.AsynchronousChannelGroup",
        "java.nio.file.WatchService");

    /** {@code Thread.Builder}, refused with its kinds although {@code Thread}, its outer type, is not refused. */
    static final String THREAD_BUILDER = "java.lang.Thread$Builder";

    /**
     * The members of {@code Thread} that read, interrupt or wait on a thread: the current thread, its name, id, state
     * and priority, interruption, {@code sleep}, {@code onSpinWait}, {@code yield} and {@code holdsLock}. Any other
     * member of {@code Thread} or of a class assignable to it is refused. javac writes {@code Object} as the owner of a
     * call to a member {@code Thread} inherits from it, such as {@code hashCode}, so the rule never sees those.
     */
    static final Set<String> THREAD_MEMBERS = Set.of(
        "currentThread", "interrupt", "isInterrupted", "interrupted", "sleep", "onSpinWait", "yield", "getName",
        "getId", "threadId", "isVirtual", "isDaemon", "getPriority", "getState", "isAlive", "toString", "holdsLock");

    /** Members of a {@code CompletionStage}, besides the ones whose names end in {@code Async}, that use the pool. */
    static final Set<String> STAGE_MEMBERS = Set.of("delayedExecutor", "defaultExecutor", "orTimeout",
        "completeOnTimeout");

    /** The members of {@code Arrays} that run on the common pool. */
    static final Set<String> PARALLEL_ARRAYS = Set.of("parallelSort", "parallelSetAll", "parallelPrefix");

    /** The members of {@code Runtime} that start a process or register a shutdown hook. */
    static final Set<String> RUNTIME_MEMBERS = Set.of("exec", "addShutdownHook", "removeShutdownHook");

    /** The JDK's packages with threads of their own. */
    static final String[] JDK_PACKAGES = {"javax.management.timer.."};

    /** Spring's scheduling and tasks, and Spring Boot's task builders and properties. */
    static final String[] SPRING_PACKAGES = {
        "org.springframework.scheduling..", "org.springframework.core.task..", "org.springframework.boot.task..",
        "org.springframework.boot.autoconfigure.task.."
    };

    /** Schedulers: Quartz, ShedLock, JobRunr, db-scheduler, XXL-JOB, ElasticJob, PowerJob. */
    static final String[] SCHEDULER_PACKAGES = {
        "org.quartz..", "net.javacrumbs.shedlock..", "org.jobrunr..", "com.github.kagkarlsson.scheduler..",
        "com.xxl.job..", "org.apache.shardingsphere.elasticjob..", "tech.powerjob.."
    };

    /**
     * Libraries with threads of their own: Reactor, RxJava 2 and 3, RxJava 1, Kotlin's coroutines, Vert.x, Akka, Pekko,
     * Guava's {@code util.concurrent}, Tomcat's thread pools, Hutool's threads and cron.
     */
    static final String[] LIBRARY_PACKAGES = {
        "reactor.core..", "io.reactivex..", "rx..", "kotlinx.coroutines..", "io.vertx..", "akka..",
        "org.apache.pekko..", "com.google.common.util.concurrent..", "org.apache.tomcat.util.threads..",
        "cn.hutool.core.thread..", "cn.hutool.cron.."
    };

    /**
     * Single types of other libraries that make threads or schedulers, or run work on them: Spring's
     * {@code FutureUtils}; commons-lang3's thread factory, timed semaphore and background initializers; Resilience4j's
     * pools, thread factory and scheduler; Micrometer's thread factory.
     */
    static final Set<String> LIBRARY_TYPES = Set.of(
        "org.springframework.util.concurrent.FutureUtils",
        "org.apache.commons.lang3.concurrent.BasicThreadFactory", "org.apache.commons.lang3.concurrent.TimedSemaphore",
        "org.apache.commons.lang3.concurrent.BackgroundInitializer",
        "org.apache.commons.lang3.concurrent.CallableBackgroundInitializer",
        "org.apache.commons.lang3.concurrent.MultiBackgroundInitializer",
        "io.github.resilience4j.core.ContextAwareScheduledThreadPoolExecutor",
        "io.github.resilience4j.core.NamingThreadFactory",
        "io.github.resilience4j.circuitbreaker.internal.SchedulerFactory",
        "io.github.resilience4j.bulkhead.ThreadPoolBulkhead",
        "io.github.resilience4j.bulkhead.internal.FixedThreadPoolBulkhead",
        "io.micrometer.core.instrument.util.NamedThreadFactory");

    /** The L2A's deprecated scheduling, to be removed in 4.0.0. */
    static final Set<String> L2A_TYPES = Set.of(
        "io.runtime.sdk.capability.SchedulingCapability", "io.runtime.sdk.capability.ScheduledTaskHandle");

    /** The L2A's types that hand out the deprecated scheduling through {@code getScheduling()}. */
    static final Set<String> L2A_SCHEDULING_OWNERS = Set.of(
        "io.runtime.sdk.context.RuntimeContext", "io.runtime.sdk.host.Host", "io.runtime.sdk.support.AbstractModule");

    private static final PackageMatchers REFUSED_PACKAGES = PackageMatchers.of(
        with(JDK_PACKAGES, with(SPRING_PACKAGES, with(SCHEDULER_PACKAGES, LIBRARY_PACKAGES))));

    private static final DescribedPredicate<JavaClass> REFUSED_JDK_TYPE =
        DescribedPredicate.describe("a refused JDK type", type -> JDK_TYPES.contains(type.getName()));

    private static final DescribedPredicate<JavaClass> SCHEDULING_OWNER = DescribedPredicate.describe(
        "a type with getScheduling()", type -> L2A_SCHEDULING_OWNERS.contains(type.getName()));

    private static final String THREAD = "java.lang.Thread";

    private static final String RUNTIME = "java.lang.Runtime";

    private static final String ARRAYS = "java.util.Arrays";

    private static final String COLLECTION = "java.util.Collection";

    private static final String BASE_STREAM = "java.util.stream.BaseStream";

    private static final String COMPLETION_STAGE = "java.util.concurrent.CompletionStage";

    private static final String CONCURRENT_HASH_MAP = "java.util.concurrent.ConcurrentHashMap";

    private static final String FILE_SYSTEM = "java.nio.file.FileSystem";

    private NoUnmanagedThreadsRule() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Refuses the JDK's threads, pools, timers, processes and shutdown hooks, work run on the JDK's common pool,
     * Spring's scheduling and tasks, schedulers, libraries with threads of their own and the L2A's deprecated
     * scheduling, in every class.
     *
     * @return ArchUnit rule instance
     */
    public static ArchRule rule() {
        return classes()
                .should(new RunOnTheRuntimesThreads())
                .because("root A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029, MANIFEST-030: a plugin runs on the "
                        + "runtime's threads only. It makes no thread, pool, timer, scheduler or process and adds no "
                        + "shutdown hook. A task is declared under tasks.provides in the manifest and implements "
                        + "ManagedTask: the runtime runs it by the manifest's trigger, deadline, concurrency and "
                        + "retries. A handler returns a CompletionStage and the runtime carries on with it; work for "
                        + "later goes out through the Outbox as an event or a command");
    }

    /**
     * Whether a type a plugin depends on is refused: by its package, its or its outer type's name, as a kind of
     * {@code Thread.Builder}, or as a class assignable to one of the JDK's types.
     */
    static boolean refusedType(JavaClass target) {
        String name = target.getName();
        return REFUSED_PACKAGES.test(target.getPackageName())
                || KnownViolations.listed(name, JDK_TYPES)
                || name.equals(THREAD_BUILDER) || name.startsWith(THREAD_BUILDER + "$")
                || KnownViolations.listed(name, LIBRARY_TYPES)
                || KnownViolations.listed(name, L2A_TYPES)
                || target.isAssignableTo(REFUSED_JDK_TYPE);
    }

    /**
     * Whether calling or referencing a method is refused, judged by its name and by what its owner is assignable to:
     * javac writes the type of the expression it is called on as the owner, such as {@code List} for
     * {@code parallelStream} or the module's own class for {@code getScheduling} inherited from {@code AbstractModule}.
     */
    static boolean refusedMethod(JavaClass owner, String method, List<JavaClass> parameters) {
        String ownerName = owner.getName();
        return (owner.isAssignableTo(THREAD) && !THREAD_MEMBERS.contains(method))
                || (ownerName.equals(RUNTIME) && RUNTIME_MEMBERS.contains(method))
                || ((method.endsWith("Async") || STAGE_MEMBERS.contains(method))
                        && owner.isAssignableTo(COMPLETION_STAGE))
                || (method.equals("parallelStream") && owner.isAssignableTo(COLLECTION))
                || (method.equals("parallel") && owner.isAssignableTo(BASE_STREAM))
                || (ownerName.equals(ARRAYS) && PARALLEL_ARRAYS.contains(method))
                || (owner.isAssignableTo(CONCURRENT_HASH_MAP) && !parameters.isEmpty()
                        && parameters.get(0).getName().equals("long"))
                || (method.equals("newWatchService") && owner.isAssignableTo(FILE_SYSTEM))
                || (method.equals("getScheduling") && owner.isAssignableTo(SCHEDULING_OWNER));
    }

    /** Whether calling or referencing a constructor is refused: one of {@code Thread} or a class assignable to it. */
    static boolean refusedConstructor(JavaClass owner) {
        return owner.isAssignableTo(THREAD);
    }

    private static String[] with(String[] packages, String... more) {
        String[] all = new String[packages.length + more.length];
        System.arraycopy(packages, 0, all, 0, packages.length);
        System.arraycopy(more, 0, all, packages.length, more.length);
        return all;
    }

    /**
     * A class depends on no refused type, and calls or references no refused method or constructor. A call creates a
     * dependency on the member's owner only, not on what it returns, so the members of {@code Thread}, a
     * {@code CompletionStage}, a collection, a stream, {@code Arrays}, {@code ConcurrentHashMap}, {@code Runtime}, a
     * {@code FileSystem} and the L2A's types are judged by the calls and references themselves. A constructor call
     * includes a subclass's {@code super(...)}, and {@code Thread::new} is a constructor reference.
     */
    private static final class RunOnTheRuntimesThreads extends ArchCondition<JavaClass> {

        RunOnTheRuntimesThreads() {
            super("make no thread, pool, timer, scheduler or process, run nothing on the JDK's common pool and use no "
                    + "library's threads or the L2A's deprecated scheduling");
        }

        @Override
        public void check(JavaClass type, ConditionEvents events) {
            for (Dependency dependency : type.getDirectDependenciesFromSelf()) {
                if (refusedType(dependency.getTargetClass())) {
                    events.add(SimpleConditionEvent.violated(type, dependency.getDescription()));
                }
            }
            List<JavaCodeUnitAccess<?>> constructors = new ArrayList<>(type.getConstructorCallsFromSelf());
            constructors.addAll(type.getConstructorReferencesFromSelf());
            for (JavaCodeUnitAccess<?> access : constructors) {
                if (refusedConstructor(access.getTargetOwner())) {
                    events.add(SimpleConditionEvent.violated(type, access.getDescription()));
                }
            }
            List<JavaCodeUnitAccess<?>> methods = new ArrayList<>(type.getMethodCallsFromSelf());
            methods.addAll(type.getMethodReferencesFromSelf());
            for (JavaCodeUnitAccess<?> access : methods) {
                if (refusedMethod(access.getTargetOwner(), access.getName(),
                        access.getTarget().getRawParameterTypes())) {
                    events.add(SimpleConditionEvent.violated(type, access.getDescription()));
                }
            }
        }
    }
}
