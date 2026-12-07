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

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import io.brix.architecture.guard.testsupport.CompiledModule;
import io.brix.samples.fixturethreads.core.ExpiresHolds;
import io.runtime.sdk.capability.ScheduledTaskHandle;
import io.runtime.sdk.context.RuntimeContext;
import io.runtime.sdk.host.Host;
import io.runtime.sdk.plugin.ManagedTask;
import io.runtime.sdk.support.AbstractModule;
import java.io.IOException;
import java.lang.ref.Cleaner;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousFileChannel;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionService;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RecursiveTask;
import java.util.concurrent.SubmissionPublisher;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves that the thread rule refuses each way a plugin could run work past the runtime's threads, by the names the JDK
 * really has, and lets a class through that reads, interrupts and waits on the thread it runs on, composes completion
 * stages and shares state through locks, atomics and concurrent collections. Spring's scheduling, the schedulers and
 * the libraries with threads of their own are proved by their real names in {@code PluginProfileLibrariesTest}. A type
 * or member of a later JDK than the tests run on is held in a class file written for the test.
 */
class NoUnmanagedThreadsRuleTest {

    private static final String MODULE_CLASS = "io.brix.samples.fixturethreads.server.UsesLaterJdk";

    /** The members of {@code Thread} the rule lets through that the JDK the tests compile on may not have. */
    private static final List<String> LATER_THREAD_MEMBERS = List.of("threadId", "isVirtual");

    @Test
    @DisplayName("Creating and starting a thread fails, and so does a reference to its constructor")
    void creatingAThreadFails() {
        assertRejects(StartsThread.class, "calls constructor <java.lang.Thread.<init>(java.lang.Runnable)>",
            "calls method <java.lang.Thread.start()>");
        assertRejects(ReferencesThreadConstructor.class,
            "references constructor <java.lang.Thread.<init>(java.lang.Runnable)>");
    }

    @Test
    @DisplayName("A thread of the module's own class fails: its super(), creating it and starting it")
    void ownThreadClassFails() {
        assertRejects(Worker.class, "calls constructor <java.lang.Thread.<init>()>");
        assertRejects(StartsWorker.class, "calls constructor <" + Worker.class.getName() + ".<init>()>",
            "calls method <" + Worker.class.getName() + ".start()>");
    }

    @Test
    @DisplayName("Changing a thread fails: a member of Thread the rule does not list")
    void changingAThreadFails() {
        assertRejects(ChangesThread.class, "calls method <java.lang.Thread.setDaemon(boolean)>",
            "calls method <java.lang.Thread.setName(java.lang.String)>",
            "calls method <java.lang.Thread.setDefaultUncaughtExceptionHandler(");
    }

    @Test
    @DisplayName("A thread group fails")
    void threadGroupFails() {
        assertRejects(HoldsThreadGroup.class, "has type <java.lang.ThreadGroup>");
    }

    @Test
    @DisplayName("A later JDK's virtual and platform threads fail by their builders and methods; a thread's id and "
        + "kind pass")
    void laterThreadsFail(@TempDir Path directory) throws IOException {
        for (String builder : List.of("java.lang.Thread$Builder", "java.lang.Thread$Builder$OfVirtual",
                "java.lang.Thread$Builder$OfPlatform")) {
            assertRejects(MODULE_CLASS, CompiledModule.withFieldOf(Files.createTempDirectory(directory, "module"),
                MODULE_CLASS, builder), "has type <" + builder + ">");
        }
        Map<String, String> starts = Map.of("ofVirtual", "()Ljava/lang/Thread$Builder$OfVirtual;",
            "ofPlatform", "()Ljava/lang/Thread$Builder$OfPlatform;",
            "startVirtualThread", "(Ljava/lang/Runnable;)Ljava/lang/Thread;");
        for (Map.Entry<String, String> start : starts.entrySet()) {
            JavaClasses module = CompiledModule.callingInClassFile(Files.createTempDirectory(directory, "module"),
                MODULE_CLASS, "java.lang.Thread", start.getKey(), start.getValue(), true);
            assertRejects(MODULE_CLASS, module, "calls method <java.lang.Thread." + start.getKey() + "(");
        }
        Map<String, String> reads = Map.of("threadId", "()J", "isVirtual", "()Z");
        assertEquals(Set.copyOf(LATER_THREAD_MEMBERS), reads.keySet());
        for (Map.Entry<String, String> read : reads.entrySet()) {
            JavaClasses module = CompiledModule.callingInClassFile(Files.createTempDirectory(directory, "module"),
                MODULE_CLASS, "java.lang.Thread", read.getKey(), read.getValue(), false);
            assertTrue(module.get(MODULE_CLASS).getMethodCallsFromSelf().stream()
                .anyMatch(call -> call.getName().equals(read.getKey())), read.getKey());
            assertDoesNotThrow(() -> NoUnmanagedThreadsRule.rule().check(module), read.getKey());
        }
    }

    @Test
    @DisplayName("Making a pool fails: Executors, a pool's constructor and its rejection policy")
    void makingAPoolFails() {
        assertRejects(MakesPools.class, "calls method <java.util.concurrent.Executors.newFixedThreadPool(int)>",
            "calls constructor <java.util.concurrent.ThreadPoolExecutor.<init>(",
            "calls constructor <java.util.concurrent.ThreadPoolExecutor$CallerRunsPolicy.<init>()>");
    }

    @Test
    @DisplayName("Holding a pool, a thread factory, a fork-join worker or a completion service fails, and so does "
        + "being an executor")
    void holdingAPoolFails() {
        assertRejects(HoldsPools.class, "has type <java.util.concurrent.ExecutorService>",
            "has type <java.util.concurrent.ThreadFactory>", "has type <java.util.concurrent.ForkJoinWorkerThread>",
            "has type <java.util.concurrent.CompletionService>");
        assertRejects(IsExecutor.class, "implements interface <java.util.concurrent.Executor>");
    }

    @Test
    @DisplayName("The common pool fails, and so does a fork-join task of the module's own")
    void forkJoinFails() {
        assertRejects(UsesCommonPool.class, "calls method <java.util.concurrent.ForkJoinPool.commonPool()>");
        assertRejects(Sum.class, "extends class <java.util.concurrent.RecursiveTask>");
    }

    @Test
    @DisplayName("A later JDK's structured task scope fails")
    void structuredTaskScopeFails(@TempDir Path directory) {
        String scope = "java.util.concurrent.StructuredTaskScope";

        assertRejects(MODULE_CLASS, CompiledModule.withFieldOf(directory, MODULE_CLASS, scope),
            "has type <" + scope + ">");
    }

    @Test
    @DisplayName("Running work on the common pool through a completion stage fails: *Async, with an executor or "
        + "without, called or referenced, and the members that use the pool or its timer thread")
    void asyncStagesFail() {
        assertRejects(RunsAsync.class,
            "calls method <java.util.concurrent.CompletableFuture.supplyAsync(java.util.function.Supplier)>",
            "calls method <java.util.concurrent.CompletableFuture.runAsync(java.lang.Runnable)>",
            "calls method <java.util.concurrent.CompletableFuture.thenApplyAsync(java.util.function.Function)>",
            "calls method <java.util.concurrent.CompletionStage.thenAcceptAsync(java.util.function.Consumer, "
                + "java.util.concurrent.Executor)>",
            "references method <java.util.concurrent.CompletableFuture.supplyAsync(java.util.function.Supplier)>");
        assertRejects(UsesStagePool.class,
            "calls method <java.util.concurrent.CompletableFuture.delayedExecutor(long, "
                + "java.util.concurrent.TimeUnit)>",
            "calls method <java.util.concurrent.CompletableFuture.defaultExecutor()>",
            "calls method <java.util.concurrent.CompletableFuture.orTimeout(long, java.util.concurrent.TimeUnit)>",
            "calls method <java.util.concurrent.CompletableFuture.completeOnTimeout(java.lang.Object, long, "
                + "java.util.concurrent.TimeUnit)>");
    }

    @Test
    @DisplayName("Parallel streams fail, called or referenced, and so do the parallel members of Arrays; javac writes "
        + "the declaring type, Collection, as the owner of a method reference")
    void parallelStreamsFail() {
        assertRejects(StreamsInParallel.class, "calls method <java.util.List.parallelStream()>",
            "references method <java.util.Collection.parallelStream()>",
            "calls method <java.util.stream.Stream.parallel()>", "calls method <java.util.stream.IntStream.parallel()>",
            "calls method <java.util.Arrays.parallelSort([I)>",
            "calls method <java.util.Arrays.parallelSetAll(", "calls method <java.util.Arrays.parallelPrefix(");
    }

    @Test
    @DisplayName("The bulk operations of ConcurrentHashMap that take a parallelism threshold fail, on a subclass too")
    void parallelMapOperationsFail() {
        assertRejects(WalksMapInParallel.class,
            "calls method <java.util.concurrent.ConcurrentHashMap.forEach(long, java.util.function.BiConsumer)>",
            "calls method <java.util.concurrent.ConcurrentHashMap.search(long, java.util.function.BiFunction)>");
        assertRejects(Registry.class, "calls method <" + Registry.class.getName()
            + ".reduceValues(long, java.util.function.BiFunction)>");
    }

    @Test
    @DisplayName("Timers fail: java.util.Timer, a timer task of the module's own, Swing's and JMX's timers")
    void timersFail() {
        assertRejects(StartsTimers.class, "calls constructor <java.util.Timer.<init>()>",
            "calls constructor <javax.swing.Timer.<init>(int, java.awt.event.ActionListener)>",
            "calls constructor <javax.management.timer.Timer.<init>()>");
        assertRejects(Tick.class, "extends class <java.util.TimerTask>");
    }

    @Test
    @DisplayName("The JDK's other types with threads fail: Cleaner, a publisher, a watch service and the asynchronous "
        + "file channel and channel group")
    void otherThreadedTypesFail() {
        assertRejects(UsesThreadedTypes.class, "calls method <java.lang.ref.Cleaner.create()>",
            "calls constructor <java.util.concurrent.SubmissionPublisher.<init>()>",
            "calls method <java.nio.file.FileSystem.newWatchService()>", "has type <java.nio.file.WatchService>",
            "calls method <java.nio.channels.AsynchronousFileChannel.open(",
            "has type <java.nio.channels.AsynchronousChannelGroup>");
    }

    @Test
    @DisplayName("Starting or reaching a process fails, the nested redirect type too, and so do shutdown hooks")
    void processesAndShutdownHooksFail() {
        assertRejects(StartsProcesses.class,
            "calls constructor <java.lang.ProcessBuilder.<init>([Ljava.lang.String;)>",
            "gets field <java.lang.ProcessBuilder$Redirect.INHERIT>", "has parameter of type <java.lang.Process>",
            "calls method <java.lang.ProcessHandle.current()>",
            "calls method <java.lang.Runtime.exec([Ljava.lang.String;)>");
        assertRejects(AddsShutdownHook.class, "calls method <java.lang.Runtime.addShutdownHook(java.lang.Thread)>",
            "calls method <java.lang.Runtime.removeShutdownHook(java.lang.Thread)>");
    }

    @Test
    @DisplayName("The L2A's deprecated scheduling fails: getScheduling() of the runtime context, the host and a module "
        + "class, and the capability and its handle")
    void deprecatedSchedulingFails() {
        assertRejects(SchedulesThroughContext.class,
            "calls method <io.runtime.sdk.context.RuntimeContext.getScheduling()>",
            "calls method <io.runtime.sdk.capability.SchedulingCapability.scheduleOnce(");
        assertRejects(AsksHost.class, "calls method <io.runtime.sdk.host.Host.getScheduling()>");
        assertRejects(LegacyModule.class, "calls method <" + LegacyModule.class.getName() + ".getScheduling()>");
        assertRejects(HoldsTaskHandle.class, "has type <io.runtime.sdk.capability.ScheduledTaskHandle>");
    }

    @Test
    @DisplayName("A plugin that reads, interrupts and waits on its thread, composes stages, shares state safely and "
        + "runs a managed task passes; it uses every member of Thread the rule lists")
    void managedWorkPasses() {
        JavaClasses classes = new ClassFileImporter().importPackages("io.brix.samples.fixturethreads.core");

        assertTrue(classes.get(ExpiresHolds.class).isAssignableTo(ManagedTask.class), "the fixture runs a task");
        Set<String> members = new TreeSet<>(LATER_THREAD_MEMBERS);
        for (JavaClass type : classes) {
            type.getMethodCallsFromSelf().stream()
                .filter(call -> call.getTargetOwner().getName().equals("java.lang.Thread"))
                .forEach(call -> members.add(call.getName()));
        }
        assertEquals(new TreeSet<>(NoUnmanagedThreadsRule.THREAD_MEMBERS), members,
            "the fixture uses every member of Thread the rule lists");
        assertDoesNotThrow(() -> NoUnmanagedThreadsRule.rule().check(classes));
    }

    @Test
    @DisplayName("The rule says why and what to use instead")
    void failureNamesTheRootClausesAndTheWayInstead() {
        AssertionError error = assertThrows(AssertionError.class,
            () -> NoUnmanagedThreadsRule.rule().check(new ClassFileImporter().importClasses(StartsThread.class)));

        assertTrue(error.getMessage().contains("root A-24, MANIFEST-014, MANIFEST-026, MANIFEST-029, MANIFEST-030"),
            error.getMessage());
        assertTrue(error.getMessage().contains("tasks.provides"), error.getMessage());
        assertTrue(error.getMessage().contains("ManagedTask"), error.getMessage());
        assertTrue(error.getMessage().contains("returns a CompletionStage"), error.getMessage());
        assertTrue(error.getMessage().contains("through the Outbox"), error.getMessage());
    }

    private static void assertRejects(Class<?> violating, String... refused) {
        assertRejects(violating.getName(), new ClassFileImporter().importClasses(violating), refused);
    }

    private static void assertRejects(String violating, JavaClasses classes, String... refused) {
        AssertionError error = assertThrows(AssertionError.class, () -> NoUnmanagedThreadsRule.rule().check(classes),
            violating);
        assertTrue(error.getMessage().contains(violating), error.getMessage());
        for (String text : refused) {
            assertTrue(error.getMessage().contains(text), text + " in " + error.getMessage());
        }
    }

    /** Creates and starts a thread: forbidden. */
    private static final class StartsThread {

        void start(Runnable work) {
            new Thread(work).start();
        }
    }

    /** Hands out the thread's constructor as a thread factory: forbidden. */
    private static final class ReferencesThreadConstructor {

        Function<Runnable, Object> factory() {
            return Thread::new;
        }
    }

    /** A thread of the module's own: forbidden, by its constructor's {@code super()}. */
    private static final class Worker extends Thread {
    }

    /** Creates and starts a thread of the module's own class: forbidden. */
    private static final class StartsWorker {

        void start() {
            new Worker().start();
        }
    }

    /** Changes the thread it runs on and every thread's handler: forbidden. */
    private static final class ChangesThread {

        void change() {
            Thread.currentThread().setDaemon(true);
            Thread.currentThread().setName("mine");
            Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> { });
        }
    }

    /** Holds a thread group: forbidden. */
    private static final class HoldsThreadGroup {

        private ThreadGroup group;

        Object group() {
            return group;
        }
    }

    /** Makes pools: forbidden. */
    private static final class MakesPools {

        Object fixed() {
            return Executors.newFixedThreadPool(2);
        }

        Object constructed() {
            return new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                new ThreadPoolExecutor.CallerRunsPolicy());
        }
    }

    /** Holds a pool, a thread factory, a fork-join worker and a completion service: forbidden. */
    private static final class HoldsPools {

        private ExecutorService pool;

        private ThreadFactory factory;

        private ForkJoinWorkerThread worker;

        private CompletionService<String> completions;

        Object[] held() {
            return new Object[] {pool, factory, worker, completions};
        }
    }

    /** An executor of the module's own, even one that runs the work in place: forbidden. */
    private static final class IsExecutor implements Executor {

        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }

    /** Runs work on the common pool: forbidden. */
    private static final class UsesCommonPool {

        void run(Runnable work) {
            ForkJoinPool.commonPool().execute(work);
        }
    }

    /** A fork-join task of the module's own: forbidden. */
    private static final class Sum extends RecursiveTask<Integer> {

        @Override
        protected Integer compute() {
            return 1;
        }
    }

    /** Runs stages on the common pool, with an executor and without, and holds one of those methods: forbidden. */
    private static final class RunsAsync {

        Object run(CompletableFuture<String> future, CompletionStage<String> stage) {
            CompletableFuture.supplyAsync(() -> 1);
            CompletableFuture.runAsync(() -> { });
            future.thenApplyAsync(String::trim);
            return stage.thenAcceptAsync(value -> { }, Runnable::run);
        }

        Function<Supplier<String>, CompletableFuture<String>> reference() {
            return CompletableFuture::supplyAsync;
        }
    }

    /** Uses the members of a stage that hand out the pool or wait on its timer thread: forbidden. */
    private static final class UsesStagePool {

        Object[] use(CompletableFuture<String> future) {
            return new Object[] {CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS), future.defaultExecutor(),
                future.orTimeout(1, TimeUnit.SECONDS), future.completeOnTimeout("late", 1, TimeUnit.SECONDS)};
        }
    }

    /** Streams in parallel, called and referenced, and sorts and fills arrays in parallel: forbidden. */
    private static final class StreamsInParallel {

        long count(List<String> names, Stream<String> stream, List<List<String>> nested) {
            return names.parallelStream().count() + stream.parallel().count() + IntStream.range(0, 3).parallel().sum()
                + nested.stream().map(List::parallelStream).count();
        }

        void arrays(int[] values) {
            Arrays.parallelSort(values);
            Arrays.parallelSetAll(values, index -> index);
            Arrays.parallelPrefix(values, Integer::sum);
        }
    }

    /** Walks a concurrent map in parallel: forbidden. */
    private static final class WalksMapInParallel {

        Object walk(ConcurrentHashMap<String, Integer> totals) {
            totals.forEach(1L, (key, value) -> { });
            return totals.search(1L, (key, value) -> key);
        }
    }

    /** A concurrent map of the module's own that reduces itself in parallel: forbidden. */
    private static final class Registry extends ConcurrentHashMap<String, Integer> {

        private static final long serialVersionUID = 1L;

        Integer largest() {
            return reduceValues(1L, Integer::max);
        }
    }

    /** Starts timers: forbidden. */
    private static final class StartsTimers {

        Object[] start() {
            return new Object[] {new Timer(), new javax.swing.Timer(1000, null), new javax.management.timer.Timer()};
        }
    }

    /** A timer task of the module's own: forbidden. */
    private static final class Tick extends TimerTask {

        @Override
        public void run() {
        }
    }

    /** Uses the JDK's other types with threads of their own: forbidden. */
    private static final class UsesThreadedTypes {

        private WatchService watcher;

        private AsynchronousChannelGroup group;

        Object[] use(FileSystem files, Path path) throws IOException {
            return new Object[] {Cleaner.create(), new SubmissionPublisher<String>(), files.newWatchService(),
                AsynchronousFileChannel.open(path), watcher, group};
        }
    }

    /** Starts and reaches processes: forbidden. */
    private static final class StartsProcesses {

        Object start() throws IOException {
            return new ProcessBuilder("true").redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
        }

        Object exec() throws IOException {
            return Runtime.getRuntime().exec(new String[] {"true"});
        }

        int await(Process process) throws InterruptedException {
            return process.waitFor();
        }

        long self() {
            return ProcessHandle.current().pid();
        }
    }

    /** Adds and removes a shutdown hook: forbidden. */
    private static final class AddsShutdownHook {

        void hook(Thread hook) {
            Runtime.getRuntime().addShutdownHook(hook);
            Runtime.getRuntime().removeShutdownHook(hook);
        }
    }

    /** Schedules through the runtime context's deprecated capability: forbidden. */
    private static final class SchedulesThroughContext {

        void schedule(RuntimeContext context) {
            context.getScheduling()
                .ifPresent(scheduling -> scheduling.scheduleOnce("expire", Duration.ZERO, () -> { }));
        }
    }

    /** Asks the host whether it schedules: forbidden. */
    private static final class AsksHost {

        boolean schedules(Host host) {
            return host.getScheduling().isPresent();
        }
    }

    /** An old module that asks its context for the deprecated capability through its base class: forbidden. */
    private static final class LegacyModule extends AbstractModule {

        boolean schedules() {
            return getScheduling().isPresent();
        }
    }

    /** Holds a handle of the deprecated capability: forbidden. */
    private static final class HoldsTaskHandle {

        private ScheduledTaskHandle handle;

        Object handle() {
            return handle;
        }
    }
}
