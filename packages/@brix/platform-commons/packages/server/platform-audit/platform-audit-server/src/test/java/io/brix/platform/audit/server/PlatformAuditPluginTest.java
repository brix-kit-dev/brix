package io.brix.platform.audit.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.core.ResolvableType;
import tools.jackson.databind.json.JsonMapper;

import io.brix.platform.audit.core.repository.PlatformAuditLogRepository;
import io.brix.platform.audit.internal.PlatformAuditAdministration;
import io.brix.platform.audit.server.event.IdentityAuditFactPayload;
import io.runtime.manifest.version.BrixRange;
import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.command.CommandProviders;
import io.runtime.orchestrator.endpoint.ContractWrites;
import io.runtime.orchestrator.external.ExternalHttpRuntime;
import io.runtime.orchestrator.internalcontract.InternalContractBinder;
import io.runtime.orchestrator.invocation.RunningCall;
import io.runtime.orchestrator.operational.OperationalModuleDescriptor;
import io.runtime.orchestrator.plugin.ClasspathPluginRuntimeDescriptorResolver;
import io.runtime.orchestrator.plugin.DefaultPluginBootstrapContext;
import io.runtime.orchestrator.plugin.DefaultPluginContext;
import io.runtime.orchestrator.plugin.PluginRuntimeDescriptor;
import io.runtime.orchestrator.query.QueryRuntime;
import io.runtime.sdk.capability.IdGeneratorCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.capability.UnitOfWork;
import io.runtime.sdk.plugin.EventHandler;
import io.runtime.sdk.plugin.PluginContext;

/**
 * The platform audit owner binds a handler for each event subscription it declares (root
 * BRX-RS-MANIFEST-013, MANIFEST-026), and the handler names the payload the runtime decodes.
 */
class PlatformAuditPluginTest {

    private final PluginRuntimeDescriptor descriptor = new ClasspathPluginRuntimeDescriptorResolver()
        .resolve(new PlatformAuditPlugin())
        .orElseThrow();

    @Test
    void everyManifestSubscriptionHasAHandlerFactory() {
        DefaultPluginBootstrapContext bootstrap = configured();

        assertThat(descriptor.eventSubscriptions()).containsOnlyKeys(PlatformAuditPlugin.HANDLER_IDENTITY_AUDIT_FACT);
        assertThat(bootstrap.eventHandlerFactories()).containsOnlyKeys(PlatformAuditPlugin.HANDLER_IDENTITY_AUDIT_FACT);
    }

    @Test
    void theIdentityFactHandlerRecordsThroughTheOwnersOwnRepository() {
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.repository(PlatformAuditLogRepository.class)).thenReturn(mock(PlatformAuditLogRepository.class));
        DefaultCapabilityRegistry capabilities = new DefaultCapabilityRegistry();
        capabilities.register(IdGeneratorCapability.class, mock(IdGeneratorCapability.class));
        PluginContext context = new DefaultPluginContext(descriptor, capabilities,
            owner -> "platform-audit".equals(owner) ? Optional.of(persistence) : Optional.empty(),
            QueryRuntime.unconfigured(), mock(CommandProviders.class), mock(ExternalHttpRuntime.class));

        EventHandler<?> handler = configured().eventHandlerFactories()
            .get(PlatformAuditPlugin.HANDLER_IDENTITY_AUDIT_FACT).create(context);

        assertThat(ResolvableType.forClass(handler.getClass()).as(EventHandler.class).getGeneric(0).resolve())
            .isEqualTo(IdentityAuditFactPayload.class);
        verify(persistence).repository(PlatformAuditLogRepository.class);
    }

    @Test
    void theRuntimeWritesTheContractsRecordAsACallOfItsOwn() {
        // Waits and connections design §3.5: the runtime knows the contract by its id, its owner and the method's name,
        // so that an operation's record is written after the operation's deadline too.
        List<Boolean> audits = new ArrayList<>();
        PlatformAuditAdministration owner = mock(PlatformAuditAdministration.class);
        when(owner.record(any())).then(call -> {
            audits.add(RunningCall.inAudit());
            return null;
        });
        when(owner.query(any())).then(call -> {
            audits.add(RunningCall.inAudit());
            return null;
        });
        PersistenceCapability persistence = mock(PersistenceCapability.class);
        when(persistence.unitOfWork()).thenReturn(new UnitOfWork() {
            @Override
            public <T> T required(Supplier<T> work) {
                return work.get();
            }

            @Override
            public <T> T readOnly(Supplier<T> work) {
                return work.get();
            }
        });
        DefaultCapabilityRegistry registry = new DefaultCapabilityRegistry();
        registry.register(PlatformAuditAdministration.class, owner);
        InternalContractBinder binder = new InternalContractBinder(registry, registry, getClass().getClassLoader(),
            id -> Optional.of(persistence), new ContractWrites(() -> null, JsonMapper.builder().build()));
        binder.bindPlugin(descriptor, new PlatformAuditInternalContractProvider(),
            Set.of(PlatformAuditAdministration.class));
        binder.activateAndFreeze();

        PlatformAuditAdministration bound = binder.require(new OperationalModuleDescriptor.RequiredInternalContract(
            PlatformAuditAdministration.CONTRACT_ID, PlatformAuditAdministration.class.getName(),
            BrixRange.parse(">=1.1.0 <2.0.0"), true, "test.allowlist"), PlatformAuditAdministration.class);
        bound.record(null);
        bound.query(null);

        assertThat(audits).containsExactly(true, false);
    }

    private DefaultPluginBootstrapContext configured() {
        DefaultPluginBootstrapContext bootstrap = new DefaultPluginBootstrapContext(descriptor);
        new PlatformAuditPlugin().configure(bootstrap);
        return bootstrap;
    }
}
