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
package io.infra.adapter.persistence.jpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.infra.adapter.persistence.jpa.ConnectionQuotas.Use;
import io.infra.adapter.persistence.jpa.ConnectionReserve.Place;
import io.runtime.orchestrator.invocation.ConnectionQuotaException;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.invocation.RuntimeInvocation;
import io.runtime.orchestrator.invocation.RuntimeInvocation.Kind;
import io.runtime.orchestrator.invocation.RuntimeInvocations;
import io.runtime.sdk.plugin.AccessDecision;
import io.runtime.sdk.plugin.CallerIdentity;
import io.runtime.sdk.plugin.CancellationSignal;
import io.runtime.sdk.plugin.InvocationScope;

/**
 * How many connections one endpoint, and one plugin, may have at once (root BRX-RS-RESILIENCE-003; waits and connections
 * design §3.4, D389). The pool has 20 connections and leaves 17 for new work, as the host's does. Each {@link Call} is one
 * of the host's, on a thread of its own.
 */
class ConnectionQuotasTest {

    private static final Duration LONG = Duration.ofSeconds(20);

    private final ConnectionReserve reserve = new ConnectionReserve(20, Duration.ofSeconds(30), 0);
    /** The quotas alone, with requests that wait for longer than the test takes. */
    private final ConnectionQuotas quotas = new ConnectionQuotas(17, LONG);
    private final List<Call> calls = new ArrayList<>();

    @AfterEach
    void stop() {
        calls.forEach(call -> call.thread.shutdownNow());
    }

    @ParameterizedTest
    @CsvSource({"17, 4, 8, 6", "7, 2, 3, 2", "47, 12, 23, 17", "2, 1, 1, 1", "1, 1, 1, 1"})
    void anEndpointMayHaveAQuarterOfTheConnectionsForNewWorkAndAPluginHalf(int newWork, int endpoint, int plugin,
            int messagesAndTasks) {
        assertEquals(endpoint, ConnectionQuotas.forEndpoint(newWork));
        assertEquals(plugin, ConnectionQuotas.forPlugin(newWork));
        assertEquals(messagesAndTasks, ConnectionQuotas.forMessagesAndTasks(newWork));
    }

    @Test
    void aSlowEndpointHasFourAndASlowPluginEightWhileTheOthersGoOn() throws Exception {
        List<Place> taken = take(4, "slow", Kind.HTTP, "slow.one");
        ConnectionQuotaException endpoint = refused(endpoint("slow", "slow.one"));
        assertEquals("endpoint", endpoint.limited());
        assertEquals(4, endpoint.limit());

        // Another endpoint of the same plugin, its messages and its tasks go on until they have eight together.
        taken.addAll(take(2, "slow", Kind.HTTP, "slow.two"));
        taken.addAll(take(1, "slow", Kind.EVENT, "slow.on-event"));
        taken.addAll(take(1, "slow", Kind.TASK, "slow.nightly"));
        ConnectionQuotaException plugin = refused(endpoint("slow", "slow.two"));
        assertEquals("plugin", plugin.limited());
        assertEquals(8, plugin.limit());
        assertEquals(new RunningCall.Entry("slow", "http", "slow.two"), plugin.entry());

        // The other plugins still have nine.
        take(4, "other", Kind.HTTP, "other.one");
        take(4, "other", Kind.HTTP, "other.two");
        take(1, "third", Kind.HTTP, "third.one");

        taken.get(0).leave();
        assertNotNull(endpoint("slow", "slow.one").takes());
    }

    @Test
    void messagesAndTasksLeaveAQuarterOfTheirPluginsPartToItsEndpoints() throws Exception {
        List<Place> taken = take(4, "busy", Kind.TASK, "busy.nightly");
        taken.addAll(take(1, "busy", Kind.EVENT, "busy.on-event"));
        taken.addAll(take(1, "busy", Kind.COMMAND, "busy.on-command"));
        ConnectionQuotaException message = refused(call("busy", Kind.EVENT, "busy.on-event"));
        assertEquals("messages-and-tasks", message.limited());
        assertEquals(6, message.limit());

        // A message that waits keeps no request back, and gets the first connection that a message or a task gives back.
        Future<Place> waiting = waits("busy", Kind.EVENT, "busy.on-event");
        List<Place> requests = take(2, "busy", Kind.HTTP, "busy.one");
        assertEquals("plugin", refused(endpoint("busy", "busy.one")).limited());
        requests.get(0).leave();
        assertFalse(waiting.isDone());
        taken.get(0).leave();
        assertNotNull(waiting.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aCallThatHasBegunGetsItsNextConnectionAndThatCountsToo() throws Exception {
        List<Call> begun = new ArrayList<>();
        for (int each = 0; each < 4; each++) {
            Call call = endpoint("slow", "slow.one");
            call.takes();
            begun.add(call);
        }
        // Each of the four is at its endpoint's limit, and at its plugin's from the second one on.
        List<Place> second = new ArrayList<>();
        for (Call call : begun) {
            second.add(call.takes());
        }
        assertEquals("plugin", refused(call("slow", Kind.HTTP, "slow.two")).limited());

        second.get(0).leave();
        assertNotNull(endpoint("slow", "slow.two").takes());
    }

    @Test
    void whatACallTakesThroughAQueryCountsForTheCallItself() throws Exception {
        // The endpoint has no table of its own, as a console's: the provider's unit of work takes the call's first one.
        for (int each = 0; each < 4; each++) {
            Call console = endpoint("console", "console.overview");
            assertNotNull(console.in(() -> within(Kind.QUERY, "tenants", "tenants.count", () -> reserve.enter(0))));
        }

        assertEquals(new RunningCall.Entry("console", "http", "console.overview"),
            refused(endpoint("console", "console.overview")).entry());
        assertNotNull(endpoint("tenants", "tenants.list").takes());
    }

    @Test
    void theHostsOwnWorkAndAuditRecordsHaveNoLimit() throws Exception {
        take(4, "slow", Kind.HTTP, "slow.one");
        take(4, "slow", Kind.HTTP, "slow.two");

        Call relay = call(null, null, null);
        assertNotNull(relay.takes());
        // The record of a call that got no connection is just the one to write.
        assertNotNull(endpoint("slow", "slow.one").in(() -> RunningCall.audit(() -> {
            try {
                return reserve.enter(0);
            } catch (Exception refused) {
                throw new IllegalStateException(refused);
            }
        })));
    }

    @Test
    void aRequestWaitsForASecondAndAMessageForAsLongAsItHasTime() throws Exception {
        List<Place> taken = take(4, "slow", Kind.HTTP, "slow.one");
        taken.addAll(take(4, "slow", Kind.HTTP, "slow.two"));
        Future<Place> message = call("slow", Kind.EVENT, "slow.on-event").asks(LONG);

        long asked = System.nanoTime();
        refused(endpoint("slow", "slow.one").asks(LONG));
        double seconds = (System.nanoTime() - asked) / 1e9;

        assertTrue(seconds >= 1 && seconds < 2.5, () -> seconds + " s");
        assertFalse(message.isDone());
        taken.get(0).leave();
        assertTrue(message.get(10, TimeUnit.SECONDS).waited());
    }

    @Test
    void whoComesFirstGoesFirstAndNobodyWaitsBehindACallThatItsOwnEndpointKeepsBack() throws Exception {
        List<Place> first = take(4, "slow", Kind.HTTP, "slow.one");
        List<Place> second = take(4, "slow", Kind.HTTP, "slow.two");
        Future<Place> one = waits("slow", Kind.EVENT, "slow.on-event");
        Future<Place> other = waits("slow", Kind.EVENT, "slow.on-event");
        assertFalse(one.isDone() || other.isDone());

        second.get(0).leave();
        assertNotNull(one.get(10, TimeUnit.SECONDS));
        assertFalse(other.isDone());

        second.get(1).leave();
        assertNotNull(other.get(10, TimeUnit.SECONDS));

        // The endpoint has its four: the request that waits for it lets the message behind it go by.
        Future<Place> request = waits("slow", Kind.HTTP, "slow.one");
        Future<Place> behind = waits("slow", Kind.EVENT, "slow.on-event");
        second.get(2).leave();
        assertNotNull(behind.get(10, TimeUnit.SECONDS));
        first.get(0).leave();
        assertNotNull(request.get(10, TimeUnit.SECONDS));
    }

    @Test
    void whoAsksGoesBehindThoseWhoWait() throws Exception {
        for (int round = 0; round < 20; round++) {
            List<Place> taken = take(6, "slow", Kind.EVENT, "slow.on-event");
            Call running = call("slow", Kind.EVENT, "slow.on-event");
            Future<Place> waiting = waits("slow", Kind.EVENT, "slow.on-event");

            // The one that waits is woken, and has not run yet when the other asks.
            Place overtakes = running.in(() -> {
                taken.get(0).leave();
                try {
                    return reserve.enter(0);
                } catch (ConnectionQuotaException refused) {
                    return null;
                }
            });

            assertEquals(null, overtakes);
            waiting.get(10, TimeUnit.SECONDS).leave();
            taken.subList(1, 6).forEach(Place::leave);
        }
    }

    @Test
    void whoGivesUpJustWhenAConnectionComesBackLeavesItToTheNext() throws Exception {
        for (int round = 0; round < 200; round++) {
            List<Use> taken = begin(6, Kind.EVENT, "slow", "slow.on-event");
            long gone = System.nanoTime() + Duration.ofMillis(5).toNanos();
            Future<Use> first = asks(Kind.EVENT, "slow", "slow.on-event", Duration.ofMillis(5));
            while (quotas.waiting() == 0 && !first.isDone()) {
                Thread.onSpinWait();
            }
            Future<Use> next = asks(Kind.EVENT, "slow", "slow.on-event", LONG);
            LockSupport.parkNanos(gone - System.nanoTime());
            taken.get(0).leave();

            try {
                first.get(10, TimeUnit.SECONDS).leave();
            } catch (ExecutionException refused) {
                assertInstanceOf(ConnectionQuotaException.class, refused.getCause());
            }
            next.get(10, TimeUnit.SECONDS).leave();
            taken.subList(1, 6).forEach(Use::leave);
        }
    }

    @Test
    void sixtyFourShortRequestsAtOnceAreAllServed() throws Exception {
        List<Future<Boolean>> requests = new ArrayList<>();
        for (int each = 0; each < 64; each++) {
            Call request = endpoint("busy", "busy.one");
            requests.add(request.thread.submit(() -> within(Kind.HTTP, "busy", "busy.one", () -> {
                Place place = reserve.enter(LONG.toNanos());
                Thread.sleep(20);
                place.leave();
                return true;
            })));
        }

        for (Future<Boolean> request : requests) {
            assertTrue(request.get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void aHundredRequestsWaitAndOneMoreIsRefusedAtOnce() throws Exception {
        List<Use> begun = begin(4, Kind.HTTP, "slow", "slow.one");
        List<Future<Use>> waiting = new ArrayList<>();
        for (int each = 0; each < ConnectionQuotas.REQUESTS; each++) {
            waiting.add(asks(Kind.HTTP, "slow", "slow.one", LONG));
        }
        awaitWaiting(ConnectionQuotas.REQUESTS);

        ConnectionQuotaException refused = refused(asks(Kind.HTTP, "slow", "slow.one", LONG));

        assertEquals("host", refused.limited());
        assertEquals(100, refused.limit());
        assertTrue(waiting.stream().noneMatch(Future::isDone));
        // A message takes no thread of the web server, so it waits all the same.
        begin(4, Kind.EVENT, "slow", "slow.on-event");
        Future<Use> message = asks(Kind.EVENT, "slow", "slow.on-event", LONG);
        awaitWaiting(ConnectionQuotas.REQUESTS + 1);
        // Whoever goes on makes room for one more.
        begun.get(0).leave();
        awaitWaiting(ConnectionQuotas.REQUESTS);
        assertFalse(message.isDone());
        Future<Use> next = asks(Kind.HTTP, "slow", "slow.one", LONG);
        awaitWaiting(ConnectionQuotas.REQUESTS + 1);
        assertFalse(next.isDone());
    }

    @Test
    void aSlowPluginDoesNotKeepTheRequestsOfOthersFromWaiting() throws Exception {
        // Both endpoints of the slow plugin hang, and their callers have all the places to wait in.
        begin(4, Kind.HTTP, "slow", "slow.one");
        begin(4, Kind.HTTP, "slow", "slow.two");
        List<Future<Use>> slow = new ArrayList<>();
        for (int each = 0; each < ConnectionQuotas.REQUESTS; each++) {
            slow.add(asks(Kind.HTTP, "slow", each % 2 == 0 ? "slow.one" : "slow.two", LONG));
            awaitWaiting(each + 1);
        }
        List<Use> begun = begin(4, Kind.HTTP, "other", "other.one");

        List<Future<Use>> others = new ArrayList<>();
        for (int each = 0; each < 50; each++) {
            others.add(asks(Kind.HTTP, "other", "other.one", LONG));
            // The last to come of the plugin with the most gives its place up.
            assertEquals("host", refused(slow.get(ConnectionQuotas.REQUESTS - 1 - each)).limited());
        }

        // Both have as many now, and who comes next is one too many of its own plugin.
        assertEquals("host", refused(asks(Kind.HTTP, "other", "other.one", LONG)).limited());
        assertEquals("host", refused(asks(Kind.HTTP, "slow", "slow.one", LONG)).limited());
        assertTrue(slow.subList(0, 50).stream().noneMatch(Future::isDone));
        assertTrue(others.stream().noneMatch(Future::isDone));
        begun.get(0).leave();
        assertTrue(others.get(0).get(10, TimeUnit.SECONDS).waited());
    }

    @Test
    void whoGetsNoConnectionAfterAllCountsForNobody() throws Exception {
        // Audit records have all connections, so the calls pass their quota and find none.
        List<Place> all = new ArrayList<>();
        for (int each = 0; each < 20; each++) {
            all.add(call(null, null, null).in(() -> RunningCall.audit(() -> {
                try {
                    return reserve.enter(0);
                } catch (Exception refused) {
                    throw new IllegalStateException(refused);
                }
            })));
        }
        for (int each = 0; each < 10; each++) {
            assertEquals(null, endpoint("slow", "slow.one").asks(Duration.ZERO).get(10, TimeUnit.SECONDS));
        }
        all.forEach(Place::leave);

        take(4, "slow", Kind.HTTP, "slow.one");
    }

    private List<Place> take(int connections, String plugin, Kind kind, String entry) throws Exception {
        List<Place> places = new ArrayList<>();
        for (int each = 0; each < connections; each++) {
            places.add(call(plugin, kind, entry).takes());
        }
        return places;
    }

    /** Lets calls begin that hold one connection each, by the quotas alone. */
    private List<Use> begin(int connections, Kind kind, String plugin, String entry) throws Exception {
        List<Use> uses = new ArrayList<>();
        for (int each = 0; each < connections; each++) {
            uses.add(asks(kind, plugin, entry, Duration.ZERO).get(10, TimeUnit.SECONDS));
        }
        return uses;
    }

    private Future<Use> asks(Kind kind, String plugin, String entry, Duration wait) {
        return call(plugin, kind, entry).thread.submit(
            () -> within(kind, plugin, entry, () -> quotas.enter(false, wait.toNanos())));
    }

    private void awaitWaiting(int expected) {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (quotas.waiting() != expected) {
            assertTrue(System.nanoTime() < end, () -> quotas.waiting() + " wait, not " + expected);
            Thread.onSpinWait();
        }
    }

    /** Asks for a connection that is not free, and returns once the call waits for it. */
    private Future<Place> waits(String plugin, Kind kind, String entry) throws Exception {
        long before = asleep();
        Future<Place> place = call(plugin, kind, entry).asks(LONG);
        awaitAsleep(before + 1);
        return place;
    }

    private void awaitAsleep(long expected) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (asleep() != expected) {
            assertTrue(System.nanoTime() < end, () -> asleep() + " wait, not " + expected);
            Thread.sleep(1);
        }
    }

    private long asleep() {
        return calls.stream().filter(call -> call.worker != null && LockSupport.getBlocker(call.worker) != null
            && LockSupport.getBlocker(call.worker).getClass().getName().startsWith(ConnectionQuotas.class.getName())).count();
    }

    private ConnectionQuotaException refused(Call call) {
        return refused(call.asks(Duration.ZERO));
    }

    private static ConnectionQuotaException refused(Future<?> asked) {
        ExecutionException refused = assertThrows(ExecutionException.class, () -> asked.get(10, TimeUnit.SECONDS));
        return assertInstanceOf(ConnectionQuotaException.class, refused.getCause());
    }

    private Call endpoint(String plugin, String endpoint) {
        return call(plugin, Kind.HTTP, endpoint);
    }

    /** A call the host makes, or, without a plugin, work of the host's own. */
    private Call call(String plugin, Kind kind, String entry) {
        Call call = new Call(plugin, kind, entry);
        calls.add(call);
        return call;
    }

    private static <T> T within(Kind kind, String plugin, String entry, Callable<T> work) throws Exception {
        Instant deadline = Instant.now().plus(LONG);
        RuntimeInvocation invocation = new RuntimeInvocation(CallerIdentity.service(plugin), kind, Set.of(),
            InvocationScope.platform(), AccessDecision.none(), Optional.empty(), deadline, CancellationSignal.none(), 0);
        Exception[] failure = new Exception[1];
        T result = RuntimeInvocations.watched(invocation, entry, LONG, late -> new IllegalStateException(late), () -> {
            try {
                return work.call();
            } catch (Exception failed) {
                failure[0] = failed;
                return null;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        return result;
    }

    /** One call of the host's. It holds what it has taken until that is given back, as if its thread were still at work. */
    private final class Call {

        private final ExecutorService thread = Executors.newSingleThreadExecutor(task -> this.worker = new Thread(task));
        private final String plugin;
        private final Kind kind;
        private final String entry;
        private volatile Thread worker;

        Call(String plugin, Kind kind, String entry) {
            this.plugin = plugin;
            this.kind = kind;
            this.entry = entry;
        }

        Place takes() throws Exception {
            Place place = asks(Duration.ZERO).get(10, TimeUnit.SECONDS);
            assertNotNull(place, () -> "no connection for " + entry);
            return place;
        }

        Future<Place> asks(Duration wait) {
            Callable<Place> asks = () -> reserve.enter(wait.toNanos());
            return thread.submit(plugin == null ? asks : () -> within(kind, plugin, entry, asks));
        }

        <T> T in(Callable<T> work) throws Exception {
            return thread.submit(plugin == null ? work : () -> within(kind, plugin, entry, work)).get(10, TimeUnit.SECONDS);
        }
    }
}
