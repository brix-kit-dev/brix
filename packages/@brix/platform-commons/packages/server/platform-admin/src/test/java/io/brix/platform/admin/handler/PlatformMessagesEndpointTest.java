/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.platform.admin.handler;

import static io.brix.platform.admin.TestEndpointCalls.NO_BODY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.brix.platform.admin.TestEndpointCalls;
import io.brix.platform.admin.dto.PlatformMessagePayloadDto;
import io.brix.platform.admin.operational.PlatformAdminOperationalModule;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.internal.RecordPlatformAuditCommand;
import io.brix.platform.auth.api.PermissionCode;
import io.runtime.orchestrator.endpoint.DefaultPluginEndpointDispatcher;
import io.runtime.orchestrator.endpoint.EndpointContract;
import io.runtime.orchestrator.endpoint.EndpointRequestInvalidException;
import io.runtime.orchestrator.endpoint.EndpointResponse;
import io.runtime.orchestrator.endpoint.EndpointRoute;
import io.runtime.orchestrator.endpoint.TenantGrantTable;
import io.runtime.orchestrator.operational.OperationalBootstrapContext;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.orchestrator.operational.OperationalHandlerFactory;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.operational.OperationalModuleDescriptorLoader;
import io.runtime.orchestrator.operational.OperationalModuleIdentity;
import io.runtime.orchestrator.operational.OperationalRuntimeException;
import io.runtime.orchestrator.operational.RuntimeMessageView;
import io.runtime.orchestrator.operational.RuntimeMessageView.Handling;
import io.runtime.orchestrator.operational.RuntimeMessageView.Kind;
import io.runtime.orchestrator.operational.RuntimeMessageView.Place;
import io.runtime.orchestrator.operational.RuntimeMessageView.Status;
import io.runtime.orchestrator.operational.RuntimeOperationalView;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.plugin.EndpointHandler;
import io.runtime.sdk.plugin.ManagedTask;

/**
 * The console's three message endpoints with the shipped descriptor and schemas, through the dispatcher (super-admin
 * BRX-SA-OWNER-006, root BRX-RS-HOST-025): what they answer and refuse, and that each look is in the platform audit
 * before anything of it is given away. Who may call them is in {@code PlatformAdminEndpointAuthorizationTest}.
 */
class PlatformMessagesEndpointTest {

    private static final String LIST = "platform.messages.list.v1";
    private static final String ONE = "platform.messages.get.v1";
    private static final String PAYLOAD = "platform.messages.payload.v1";

    private static final String MESSAGE = "7291290e-2f68-40c6-95dd-fe8b84564e7e";
    private static final Instant WRITTEN = Instant.parse("2026-12-30T10:26:29.123456Z");
    /** The last digit of a number like this changes when it passes through a floating point number. */
    private static final long TENANT = 1057243065040769025L;
    private static final Map<String, List<String>> ADMINISTRATOR = Map.of(
        "x-actor-id", List.of("1001"),
        "x-auth-token-role", List.of("platform-admin"),
        "x-auth-token-type", List.of("access"),
        "x-auth-token-scope", List.of("PLATFORM"),
        "x-auth-permission", List.of(PermissionCode.PLATFORM_MESSAGE_READ, PermissionCode.PLATFORM_MESSAGE_READ_PAYLOAD));

    private final RuntimeMessageView messages = mock(RuntimeMessageView.class);
    private final PlatformAuditAdministration audit = mock(PlatformAuditAdministration.class);
    private final List<String> traces = new ArrayList<>();
    private final OperationalModuleDescriptor descriptor = new OperationalModuleDescriptorLoader().load(
        getClass().getClassLoader().getResource(OperationalModuleDescriptorLoader.DESCRIPTOR_RESOURCE));
    private final DefaultPluginEndpointDispatcher dispatcher = TestEndpointCalls.dispatcher();

    @BeforeEach
    void bindTheThreeEndpoints() {
        new PlatformAdminOperationalModule().configure(new OperationalBootstrapContext() {
            private final List<EndpointRoute> routes = new ArrayList<>();

            @Override
            public void bindEndpointHandlerFactory(String handlerId,
                    OperationalHandlerFactory<? extends EndpointHandler<?, ?>> factory) {
                if (!handlerId.startsWith("platform.messages.")) {
                    return;
                }
                OperationalModuleDescriptor.EndpointDeclaration endpoint = descriptor.endpoints().get(handlerId + ".v1");
                EndpointContract contract = endpoint.contract();
                routes.add(new EndpointRoute("platform-admin", endpoint.endpointId(), endpoint.method(),
                    endpoint.path(), endpoint.accessPolicy(), factory.create(new Context()),
                    new EndpointContract(contract.requestSchemaRef(), contract.responseSchemaRef(), contract.status(),
                        contract.timeoutPolicyRef())));
                dispatcher.replaceSnapshot(routes, TenantGrantTable.empty());
            }

            @Override
            public void bindTaskFactory(String handlerId, OperationalHandlerFactory<? extends ManagedTask> factory) {
            }
        });
    }

    @Test
    void thePageOpensWithWhatWaitsWhatHasStoppedAndTheLatestMessages() {
        when(messages.overview(any())).thenReturn(new RuntimeMessageView.Overview(
            Instant.parse("2026-12-30T10:30:00Z"),
            new RuntimeMessageView.Backlog(1L, WRITTEN, 3L, 1L, 1L),
            List.of(new RuntimeMessageView.Subscription("platform-audit", Kind.EVENT, "IdentityAuditFactRecorded", 3L, 1L)),
            List.of(
                new RuntimeMessageView.Stopped(Place.SUBSCRIPTION, "platform-audit", null, null, null,
                    "EVENT_INVALID", 1, Instant.parse("2026-12-30T10:20:00Z")),
                new RuntimeMessageView.Stopped(Place.OUTBOX, "platform-tenant", "parked-1", "TenantFirstOwnerAccepted",
                    TENANT, "EVENT_TRANSPORT_REJECTED", 5, Instant.parse("2026-12-30T10:21:00Z"))),
            List.of(
                message(MESSAGE, Kind.EVENT, null, Status.SENT, WRITTEN.plusSeconds(1), null, 1, null),
                message("command-1", Kind.COMMAND, TENANT, Status.DISCARDED, null, WRITTEN.plusSeconds(9), 5,
                    "EVENT_TRANSPORT_REJECTED")),
            "platform-identity:41,platform-tenant:7",
            List.of("IdentityAuditFactRecorded", "TenantFirstOwnerAccepted"),
            List.of()));

        // The whole answer: a payload, a partition key or a number that is not text would show here.
        assertEquals(json("""
            {
              "readAt": "2026-12-30T10:30:00Z",
              "backlog": {"waiting": 1, "waitingSince": "2026-12-30T10:26:29.123456Z", "unfinished": 3,
                "parkedInOutboxes": 1, "parkedAtSubscriptions": 1},
              "subscriptions": [{"moduleId": "platform-audit", "kind": "EVENT",
                "messageType": "IdentityAuditFactRecorded", "unfinished": 3, "parked": 1}],
              "stopped": [
                {"place": "SUBSCRIPTION", "moduleId": "platform-audit", "reasonCode": "EVENT_INVALID", "attempts": 1,
                  "since": "2026-12-30T10:20:00Z"},
                {"place": "OUTBOX", "moduleId": "platform-tenant", "messageId": "parked-1",
                  "messageType": "TenantFirstOwnerAccepted", "tenantId": "1057243065040769025",
                  "reasonCode": "EVENT_TRANSPORT_REJECTED", "attempts": 5, "since": "2026-12-30T10:21:00Z"}],
              "messages": [
                {"messageId": "7291290e-2f68-40c6-95dd-fe8b84564e7e", "kind": "EVENT",
                  "messageType": "IdentityAuditFactRecorded", "publisher": "platform-identity",
                  "writtenAt": "2026-12-30T10:26:29.123456Z", "status": "SENT",
                  "sentAt": "2026-12-30T10:26:30.123456Z", "attempts": 1,
                  "traceId": "77ae6d0774738a33b6e077a1671e1229"},
                {"messageId": "command-1", "kind": "COMMAND", "messageType": "IdentityAuditFactRecorded",
                  "publisher": "platform-identity", "tenantId": "1057243065040769025",
                  "writtenAt": "2026-12-30T10:26:29.123456Z", "status": "DISCARDED",
                  "stoppedAt": "2026-12-30T10:26:38.123456Z", "attempts": 5,
                  "reasonCode": "EVENT_TRANSPORT_REJECTED", "traceId": "77ae6d0774738a33b6e077a1671e1229"}],
              "older": "platform-identity:41,platform-tenant:7",
              "messageTypes": ["IdentityAuditFactRecorded", "TenantFirstOwnerAccepted"],
              "unread": []
            }
            """), answer(list(Map.of())));
        verify(messages).overview(RuntimeMessageView.Search.LATEST);
    }

    @Test
    void whatOnlyKafkaKnowsIsLeftOutWhileItDoesNotAnswer() {
        when(messages.overview(any())).thenReturn(new RuntimeMessageView.Overview(WRITTEN,
            new RuntimeMessageView.Backlog(2L, WRITTEN, null, 0L, null),
            List.of(new RuntimeMessageView.Subscription("platform-audit", Kind.EVENT, "IdentityAuditFactRecorded",
                null, null)),
            List.of(), List.of(), null, List.of(), List.of()));

        JsonNode answer = answer(list(Map.of()));

        assertEquals(Set.of("waiting", "waitingSince", "parkedInOutboxes"), names(answer.get("backlog")),
            "a number nobody knows is not there, and not 0");
        assertEquals(Set.of("moduleId", "kind", "messageType"), names(answer.get("subscriptions").get(0)));
        assertFalse(answer.has("older"), "there is no page after this one");
    }

    @Test
    void aModuleWhoseOutboxCannotBeReadIsNamedAndTheNumbersOfAllAreLeftOut() {
        when(messages.overview(any())).thenReturn(new RuntimeMessageView.Overview(WRITTEN,
            new RuntimeMessageView.Backlog(null, null, 0L, null, 0L), List.of(),
            List.of(new RuntimeMessageView.Stopped(Place.SUBSCRIPTION, "platform-audit", null, null, null, null, 0,
                WRITTEN)),
            List.of(sent("a", null)), null, List.of(), List.of("brix-app-tenant")));

        JsonNode answer = answer(list(Map.of()));

        assertEquals(json("[\"brix-app-tenant\"]"), answer.get("unread"));
        assertEquals(Set.of("unfinished", "parkedAtSubscriptions"), names(answer.get("backlog")));
        assertEquals(Set.of("place", "moduleId", "attempts", "since"), names(answer.get("stopped").get(0)),
            "a record that is no message, and does not even say why it stopped");
        assertEquals(1, answer.get("messages").size(), "the others' messages are there");
    }

    @Test
    void theFiltersAndThePlaceGoToTheRuntimeAsTheyCame() {
        when(messages.overview(any())).thenReturn(empty());
        String place = "whatever the runtime wrote: its own text, 41";

        answer(list(Map.of("messageType", List.of("IdentityAuditFactRecorded"), "status", List.of("PARKED"),
            "messageId", List.of(MESSAGE), "writtenBefore", List.of("2026-12-30T19:26:29.5+09:00"),
            "olderThan", List.of(place))));

        verify(messages).overview(new RuntimeMessageView.Search("IdentityAuditFactRecorded", Status.PARKED, MESSAGE,
            Instant.parse("2026-12-30T10:26:29.5Z"), place));
    }

    @ParameterizedTest
    @MethodSource("queriesTheSchemaRefuses")
    void aQueryTheSchemaRefusesNeverReachesTheRuntime(Map<String, List<String>> query) {
        assertThrows(EndpointRequestInvalidException.class, () -> list(query));

        verifyNoInteractions(messages, audit);
    }

    static Stream<Map<String, List<String>>> queriesTheSchemaRefuses() {
        return Stream.of(
            Map.of("status", List.of("RETRYING")),
            Map.of("messageType", List.of("")),
            Map.of("messageType", List.of("T".repeat(129))),
            Map.of("messageId", List.of("")),
            Map.of("messageId", List.of("m".repeat(65))),
            Map.of("messageId", List.of(MESSAGE, "another")),
            Map.of("olderThan", List.of("")),
            Map.of("olderThan", List.of("p".repeat(4097))),
            // What the page cannot ask for, it is told so: these are not left out in silence.
            Map.of("partitionKey", List.of("patient-7")),
            Map.of("tenantId", List.of("1057243065040769025")),
            Map.of("size", List.of("1000")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"yesterday", "2026-12-30", "2026-12-30T10:26:29"})
    void aTimeThatCannotBeReadIsRefusedAndNothingIsLookedAt(String time) {
        PlatformAdminEndpointException refused = assertThrows(PlatformAdminEndpointException.class,
            () -> list(Map.of("writtenBefore", List.of(time))));

        assertEquals("platform-admin.message_query_invalid", refused.errorCode().wireCode());
        assertEquals(ErrorCategory.INVALID, refused.errorCode().category());
        verifyNoInteractions(messages, audit);
    }

    @Test
    void aSearchTheRuntimeRefusesIsTheCallersMistake() {
        // A type of blanks, a time after all others, a place no answer gave: the schema takes them, the runtime does not.
        OperationalRuntimeException invalid = new OperationalRuntimeException(RuntimeMessageView.SEARCH_INVALID, "no");
        when(messages.overview(any())).thenThrow(invalid);

        PlatformAdminEndpointException refused = assertThrows(PlatformAdminEndpointException.class,
            () -> list(Map.of("messageType", List.of("   "))));

        assertEquals("platform-admin.message_query_invalid", refused.errorCode().wireCode());
        assertSame(invalid, refused.getCause());
        assertLook("MESSAGES_VIEWED", null, List.of(), "platform-admin.message_query_invalid");
    }

    @Test
    void aLookAtTheListIsRecordedOnceWithTheTenantsItSaw() {
        when(messages.overview(any())).thenReturn(new RuntimeMessageView.Overview(WRITTEN,
            new RuntimeMessageView.Backlog(0L, null, 0L, 0L, 2L), List.of(),
            List.of(stopped(910002L), stopped(-5L), stopped(0L), stopped(null)),
            List.of(sent("a", TENANT), sent("b", null), sent("c", 910001L), sent("d", TENANT)), null, List.of(), List.of()));

        answer(list(Map.of("status", List.of("SENT"))));

        // Each tenant once. A message of the platform has none, and a record of another program may name any number.
        assertLook("MESSAGES_VIEWED", null, List.of(910001L, 910002L, TENANT), null);
        verify(messages).overview(any());
    }

    @Test
    void oneMessageIsFollowedToTheModulesThatTakeIt() {
        when(messages.way(MESSAGE)).thenReturn(Optional.of(new RuntimeMessageView.Way(
            message(MESSAGE, Kind.EVENT, TENANT, Status.SENT, WRITTEN.plusSeconds(1), null, 1, null),
            List.of(
                new RuntimeMessageView.Subscriber("platform-tenant", Handling.RECORDED, WRITTEN.plusSeconds(2), null, 0),
                new RuntimeMessageView.Subscriber("brix-app-tenant", Handling.PARKED, WRITTEN.plusSeconds(3),
                    "EVENT_HANDLER_FAILED", 5),
                new RuntimeMessageView.Subscriber("platform-audit", Handling.NONE, null, null, 0)))));

        assertEquals(json("""
            {
              "message": {"messageId": "7291290e-2f68-40c6-95dd-fe8b84564e7e", "kind": "EVENT",
                "messageType": "IdentityAuditFactRecorded", "publisher": "platform-identity",
                "tenantId": "1057243065040769025", "writtenAt": "2026-12-30T10:26:29.123456Z", "status": "SENT",
                "sentAt": "2026-12-30T10:26:30.123456Z", "attempts": 1, "traceId": "77ae6d0774738a33b6e077a1671e1229"},
              "subscribers": [
                {"moduleId": "platform-tenant", "handling": "RECORDED", "at": "2026-12-30T10:26:31.123456Z", "attempts": 0},
                {"moduleId": "brix-app-tenant", "handling": "PARKED", "at": "2026-12-30T10:26:32.123456Z",
                  "reasonCode": "EVENT_HANDLER_FAILED", "attempts": 5},
                {"moduleId": "platform-audit", "handling": "NONE", "attempts": 0}]
            }
            """), answer(one(ONE, MESSAGE)));

        assertLook("MESSAGES_VIEWED", MESSAGE, List.of(TENANT), null);
    }

    @Test
    void theContentSaysWhereAValueWasLeftOutAndWhy() {
        when(messages.content(MESSAGE)).thenReturn(Optional.of(new RuntimeMessageView.Content(
            message(MESSAGE, Kind.EVENT, TENANT, Status.SENT, WRITTEN.plusSeconds(1), null, 1, null),
            List.of(new RuntimeMessageView.Part("{\"orderId\":1057243065040769025,\"patientName\":", null),
                new RuntimeMessageView.Part(null, "personal"),
                new RuntimeMessageView.Part("}", null)))));

        assertEquals(json("""
            {
              "messageId": "7291290e-2f68-40c6-95dd-fe8b84564e7e",
              "parts": [{"text": "{\\"orderId\\":1057243065040769025,\\"patientName\\":"}, {"masked": "personal"},
                {"text": "}"}]
            }
            """), answer(one(PAYLOAD, MESSAGE)));

        assertLook("MESSAGE_PAYLOAD_VIEWED", MESSAGE, List.of(TENANT), null);
    }

    @Test
    void whoeverWritesTheContentToALogWritesNothingOfIt() {
        PlatformMessagePayloadDto content = PlatformMessagePayloadDto.from(new RuntimeMessageView.Content(sent("a", null),
            List.of(new RuntimeMessageView.Part("{\"note\":\"in no log\"}", null),
                new RuntimeMessageView.Part(null, "personal"))));

        assertEquals("PlatformMessagePayloadDto[messageId=a, parts=2]", content.toString());
        assertEquals("[Part[text], Part[masked=personal]]", content.parts().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {ONE, PAYLOAD})
    void aMessageThatNoOutboxHoldsIsNotFoundAndTheLookIsRecorded(String endpointId) {
        when(messages.way("gone")).thenReturn(Optional.empty());
        when(messages.content("gone")).thenReturn(Optional.empty());

        PlatformAdminEndpointException refused = assertThrows(PlatformAdminEndpointException.class,
            () -> one(endpointId, "gone"));

        assertEquals("platform-admin.message_not_found", refused.errorCode().wireCode());
        assertEquals(ErrorCategory.NOT_FOUND, refused.errorCode().category());
        assertLook(endpointId.equals(ONE) ? "MESSAGES_VIEWED" : "MESSAGE_PAYLOAD_VIEWED", "gone", List.of(),
            "platform-admin.message_not_found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a b", "a'b", "ä"})
    void aNumberThatNoMessageHasIsRefusedBeforeTheRuntimeIsAsked(String messageId) {
        for (String endpointId : List.of(ONE, PAYLOAD)) {
            assertThrows(EndpointRequestInvalidException.class, () -> one(endpointId, messageId), endpointId);
        }
        verifyNoInteractions(messages, audit);
    }

    @ParameterizedTest
    @MethodSource("failuresOfAReading")
    void aReadThatFailsIsRecordedAndAnswersWithItsOwnCode(Throwable failure) {
        when(messages.overview(any())).thenThrow(failure);

        assertSame(failure, assertThrows(Throwable.class, () -> list(Map.of())));

        assertLook("MESSAGES_VIEWED", null, List.of(), "platform.operation_failed");
    }

    static Stream<Throwable> failuresOfAReading() {
        return Stream.of(new IllegalStateException("the outbox does not answer"), new StackOverflowError());
    }

    /** The one outbox that cannot be read may hold the message: that is no answer that there is none. */
    @ParameterizedTest
    @ValueSource(strings = {ONE, PAYLOAD})
    void aMessageThatMayBeInAnOutboxNobodyCanReadIsNotSaidToBeMissing(String endpointId) {
        PersistenceCapabilityException failure = new PersistenceCapabilityException(
            PersistenceCapabilityException.Code.REPOSITORY_REJECTED, Map.of("owner", "brix-app-tenant"));
        when(messages.way(MESSAGE)).thenThrow(failure);
        when(messages.content(MESSAGE)).thenThrow(failure);

        assertSame(failure, assertThrows(PersistenceCapabilityException.class, () -> one(endpointId, MESSAGE)));

        assertLook(endpointId.equals(ONE) ? "MESSAGES_VIEWED" : "MESSAGE_PAYLOAD_VIEWED", MESSAGE, List.of(),
            "persistence.repository_rejected");
    }

    /** Whatever came of the look: its error says something, too, such as that there is no such message. */
    @Test
    void aLookThatCannotBeRecordedGivesNothingAway() {
        IllegalStateException unavailable = new IllegalStateException("platform audit unavailable");
        when(audit.record(any())).thenThrow(unavailable);
        when(messages.overview(any())).thenReturn(empty()).thenThrow(new IllegalStateException("no outbox answers"));
        when(messages.way(MESSAGE)).thenReturn(Optional.of(new RuntimeMessageView.Way(sent(MESSAGE, TENANT), List.of())));
        when(messages.way("gone")).thenReturn(Optional.empty());
        when(messages.content(MESSAGE)).thenReturn(Optional.of(new RuntimeMessageView.Content(sent(MESSAGE, TENANT),
            List.of(new RuntimeMessageView.Part("{}", null)))));
        when(messages.content("gone")).thenReturn(Optional.empty());
        Logger logger = (Logger) LoggerFactory.getLogger(PlatformOperationAudit.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);

        try {
            for (Executable look : List.<Executable>of(
                    () -> list(Map.of()), () -> list(Map.of()), () -> one(ONE, MESSAGE), () -> one(ONE, "gone"),
                    () -> one(PAYLOAD, MESSAGE), () -> one(PAYLOAD, "gone"))) {
                PlatformAdminEndpointException refused = assertThrows(PlatformAdminEndpointException.class, look);
                assertEquals("platform-admin.audit_write_failed", refused.errorCode().wireCode());
                assertEquals(ErrorCategory.UNAVAILABLE, refused.errorCode().category());
                assertSame(unavailable, refused.getCause());
            }
        } finally {
            logger.detachAppender(logged);
        }
        // Not the event of an operation whose record is missing: nothing has happened that somebody would have to add.
        assertEquals(List.of("MESSAGES_VIEWED success", "MESSAGES_VIEWED failure", "MESSAGES_VIEWED success",
                "MESSAGES_VIEWED failure", "MESSAGE_PAYLOAD_VIEWED success", "MESSAGE_PAYLOAD_VIEWED failure"),
            logged.list.stream().map(each -> each.getArgumentArray()[0] + " " + each.getArgumentArray()[1]).toList());
        assertEquals(Set.of("ERROR event=platform.audit.look_write_failed action={} outcome={} trace={}"),
            logged.list.stream().map(each -> each.getLevel() + " " + each.getMessage()).collect(Collectors.toSet()));
        assertEquals(traces, logged.list.stream().map(each -> each.getArgumentArray()[2]).toList());
    }

    /** The one look is recorded, and once: who looked, at what, whose messages it saw, and in which trace. */
    private void assertLook(String action, String messageId, List<Long> tenants, String errorCode) {
        ArgumentCaptor<RecordPlatformAuditCommand> look = ArgumentCaptor.forClass(RecordPlatformAuditCommand.class);
        verify(audit).record(look.capture());
        assertEquals(new RecordPlatformAuditCommand(action, 1001L, "platform-admin", "MESSAGE", messageId, tenants,
            errorCode == null, "platform-message-view", errorCode, look.getValue().traceId(), null, null),
            look.getValue());
        assertEquals(List.of(look.getValue().traceId()), traces, "the trace the answer names");
    }

    private EndpointResponse list(Map<String, List<String>> query) {
        return dispatcher.invoke("GET", "/api/platform/messages", NO_BODY, query, ADMINISTRATOR, traces::add);
    }

    private EndpointResponse one(String endpointId, String messageId) {
        String path = descriptor.endpoints().get(endpointId).path().replace("{messageId}", messageId);
        return dispatcher.invoke("GET", path, NO_BODY, Map.of(), ADMINISTRATOR, traces::add);
    }

    /** The answer as whoever reads its text has it. */
    private static JsonNode answer(EndpointResponse response) {
        assertEquals(200, response.status());
        return json(response.body().toString());
    }

    private static JsonNode json(String text) {
        return JsonMapper.builder().build().readTree(text);
    }

    private static Set<String> names(JsonNode object) {
        return Set.copyOf(object.propertyNames());
    }

    private final class Context implements OperationalContext {

        @Override
        public OperationalModuleIdentity moduleIdentity() {
            return new OperationalModuleIdentity("platform-admin", "3.2.0", "platform-commons");
        }

        @Override
        public RuntimeOperationalView runtimeView() {
            return new RuntimeOperationalView() {
                @Override
                public long entryGeneration() {
                    return 1L;
                }

                @Override
                public boolean ready() {
                    return true;
                }

                @Override
                public Set<String> requiredModuleIds() {
                    return Set.of("platform-admin");
                }

                @Override
                public RuntimeMessageView messages() {
                    return messages;
                }
            };
        }

        @Override
        public <C> C requireInternalContract(Class<C> contractType) {
            assertEquals(PlatformAuditAdministration.class, contractType);
            return contractType.cast(audit);
        }
    }

    private static RuntimeMessageView.Overview empty() {
        return new RuntimeMessageView.Overview(WRITTEN, new RuntimeMessageView.Backlog(0L, null, 0L, 0L, 0L), List.of(),
            List.of(), List.of(), null, List.of(), List.of());
    }

    private static RuntimeMessageView.Stopped stopped(Long tenantId) {
        return new RuntimeMessageView.Stopped(Place.SUBSCRIPTION, "platform-audit", "stopped", "IdentityAuditFactRecorded",
            tenantId, "EVENT_HANDLER_FAILED", 5, WRITTEN);
    }

    private static RuntimeMessageView.Message sent(String messageId, Long tenantId) {
        return message(messageId, Kind.EVENT, tenantId, Status.SENT, WRITTEN.plusSeconds(1), null, 1, null);
    }

    private static RuntimeMessageView.Message message(String messageId, Kind kind, Long tenantId, Status status,
            Instant sentAt, Instant stoppedAt, int attempts, String reasonCode) {
        return new RuntimeMessageView.Message(messageId, kind, "IdentityAuditFactRecorded", "platform-identity", tenantId,
            WRITTEN, status, sentAt, stoppedAt, attempts, reasonCode, "77ae6d0774738a33b6e077a1671e1229");
    }
}
