/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.operational;

import java.util.Objects;
import java.util.Set;

import io.runtime.orchestrator.internalcontract.InternalContractBinder;

/**
 * Allowlist-enforcing operational context.
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
final class DefaultOperationalContext implements OperationalContext {

    private final OperationalModuleDescriptor descriptor;
    private final RuntimeOperationalView runtimeView;
    private final InternalContractBinder internalContracts;

    DefaultOperationalContext(
            OperationalModuleDescriptor descriptor,
            RuntimeOperationalView runtimeView,
            InternalContractBinder internalContracts) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor must not be null");
        this.runtimeView = new AllowedView(descriptor, Objects.requireNonNull(runtimeView, "runtimeView must not be null"));
        this.internalContracts = Objects.requireNonNull(internalContracts, "internalContracts must not be null");
    }

    @Override
    public OperationalModuleIdentity moduleIdentity() {
        return descriptor.identity();
    }

    @Override
    public RuntimeOperationalView runtimeView() {
        return runtimeView;
    }

    @Override
    public <C> C requireInternalContract(Class<C> contractType) {
        Objects.requireNonNull(contractType, "contractType must not be null");
        OperationalModuleDescriptor.RequiredInternalContract requirement = descriptor.requiredContracts().stream()
            .filter(candidate -> candidate.contractType().equals(contractType.getName()))
            .findFirst()
            .orElseThrow(() -> new OperationalRuntimeException(
                "internal_contract.undeclared",
                "Operational module '" + descriptor.identity().moduleId()
                    + "' requested an undeclared internal contract type"));
        if (!descriptor.privilegeAllowlist().contains(requirement.privilegeAllowlistRef())) {
            throw new OperationalRuntimeException(
                "internal_contract.privilege_denied",
                "Operational module privilege is not allowlisted");
        }
        return internalContracts.require(requirement, contractType);
    }

    /** The host's view, whose messages only a module gets that its descriptor gives the privilege (root BRX-RS-HOST-025). */
    private record AllowedView(OperationalModuleDescriptor descriptor, RuntimeOperationalView host)
            implements RuntimeOperationalView {

        @Override
        public long entryGeneration() {
            return host.entryGeneration();
        }

        @Override
        public boolean ready() {
            return host.ready();
        }

        @Override
        public Set<String> requiredModuleIds() {
            return host.requiredModuleIds();
        }

        @Override
        public RuntimeMessageView messages() {
            if (!descriptor.privilegeAllowlist().contains(RuntimeMessageView.PRIVILEGE)) {
                throw new OperationalRuntimeException("runtime_view.privilege_denied", "Operational module '"
                    + descriptor.identity().moduleId() + "' does not list the privilege " + RuntimeMessageView.PRIVILEGE);
            }
            return host.messages();
        }
    }
}
