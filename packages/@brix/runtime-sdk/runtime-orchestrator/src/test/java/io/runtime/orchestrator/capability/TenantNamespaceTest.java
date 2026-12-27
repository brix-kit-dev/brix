/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.persistence.TenantAccessPolicy;
import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.DistributedLock;
import io.runtime.sdk.capability.FileStorageCapability;
import io.runtime.sdk.capability.LockCapability;
import io.runtime.sdk.capability.StateStoreCapability;

/**
 * The runtime puts the tenant before the keys, locks and paths a module gives (multi-tenant §10, T-14; standard-link plan
 * §11.1, item 21 of the 22, D417).
 */
class TenantNamespaceTest {

    private static final Duration MINUTE = Duration.ofMinutes(1);

    /** What the host's capability was called with: the method and its text arguments. */
    private final List<String> calls = new ArrayList<>();

    @Test
    void aValueAndALockAreTheTenantsAndTheModules() {
        for (String moduleId : List.of("orders", "shipping")) {
            for (long tenant : new long[] {42, 43}) {
                calls.clear();
                StateStoreCapability state = of(moduleId, StateStoreCapability.class);
                LockCapability locks = of(moduleId, LockCapability.class);

                in(TenantScope.tenant(tenant), () -> {
                    state.get("draft:7", String.class);
                    state.put("draft:7", "a");
                    state.put("draft:7", "a", MINUTE);
                    state.putIfAbsent("draft:7", "a", MINUTE);
                    state.getAndRemove("draft:7", String.class);
                    state.exists("draft:7");
                    state.remove("draft:7");
                    locks.acquire("draft:7", MINUTE);
                    locks.tryLock("draft:7");
                    locks.tryLock("draft:7", 1, TimeUnit.SECONDS);
                    locks.isLocked("draft:7");
                    locks.isHeldByCurrentThread("draft:7");
                    locks.unlock("draft:7");
                });

                String key = tenant + ":" + moduleId + ":draft:7";
                assertEquals(List.of("get " + key, "put " + key, "put " + key, "putIfAbsent " + key, "getAndRemove " + key,
                    "exists " + key, "remove " + key, "acquire " + key, "tryLock " + key, "tryLock " + key,
                    "isLocked " + key, "isHeldByCurrentThread " + key, "unlock " + key), calls);
            }
        }
    }

    @Test
    void aFileIsTheTenantsUnderOnePathForItsModules() {
        // An event may carry the path of a file that another module reads (root BRX-RS-MESSAGE-034).
        for (String moduleId : List.of("orders", "shipping")) {
            calls.clear();
            FileStorageCapability files = of(moduleId, FileStorageCapability.class);

            in(TenantScope.tenant(42L), () -> {
                files.download("orders/7.pdf");
                files.exists("orders/7.pdf");
                files.getFileSize("orders/7.pdf");
                files.generateSignedUrl("orders/7.pdf");
                files.generateSignedUrl("orders/7.pdf", MINUTE);
                files.copy("orders/7.pdf", moduleId + "/8.pdf");
            });

            String path = "42/orders/7.pdf";
            assertEquals(List.of("download " + path, "exists " + path, "getFileSize " + path, "generateSignedUrl " + path,
                "generateSignedUrl " + path, "copy " + path + " 42/" + moduleId + "/8.pdf"), calls);
        }
    }

    @Test
    void onlyTheModuleThatAPathStartsWithWritesTheFile() {
        // One plugin owns a collection of objects and writes it (root BRX-RS-DATA-001, BRX-RS-DATA-002).
        FileStorageCapability owner = of("orders", FileStorageCapability.class);
        in(TenantScope.tenant(42L), () -> {
            assertEquals("orders/7.pdf", owner.upload("orders/7.pdf", new ByteArrayInputStream(new byte[1]),
                "application/pdf", 1));
            owner.generatePresignedUploadUrl("orders/7.pdf");
            owner.generatePresignedUploadUrl("orders/7.pdf", MINUTE);
            owner.delete("orders/7.pdf");
        });
        String path = "42/orders/7.pdf";
        assertEquals(List.of("upload " + path + " application/pdf", "generatePresignedUploadUrl " + path,
            "generatePresignedUploadUrl " + path, "delete " + path), calls);

        calls.clear();
        for (String moduleId : List.of("shipping", "order", "orders-archive")) {
            FileStorageCapability other = of(moduleId, FileStorageCapability.class);
            in(TenantScope.tenant(42L), () -> {
                for (Runnable write : List.<Runnable>of(
                        () -> other.upload("orders/7.pdf", InputStream.nullInputStream(), "application/pdf", 1),
                        () -> other.generatePresignedUploadUrl("orders/7.pdf"),
                        () -> other.generatePresignedUploadUrl("orders/7.pdf", MINUTE),
                        () -> other.copy(moduleId + "/7.pdf", "orders/7.pdf"),
                        () -> other.delete("orders/7.pdf"))) {
                    IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, write::run);
                    assertTrue(refused.getMessage().contains(moduleId + "/"), refused.getMessage());
                }
            });
        }
        assertEquals(List.of(), calls);
    }

    @Test
    void aPathThatLeavesItsTenantIsRefused() {
        FileStorageCapability files = of("orders", FileStorageCapability.class);

        for (String path : Arrays.asList("../43/orders/7.pdf", "orders/../../43/7.pdf", "orders/./7.pdf", "/orders/7.pdf",
                "orders/ ../43/7.pdf", "orders//7.pdf", "orders/", "..\\43\\7.pdf", "", " ", null)) {
            in(TenantScope.tenant(42L), () -> {
                assertThrows(IllegalArgumentException.class, () -> files.download(path), path);
                assertThrows(IllegalArgumentException.class, () -> files.copy("orders/7.pdf", path), path);
            });
        }
        assertEquals(List.of(), calls);
    }

    @Test
    void aCallForNoTenantHasANamespaceOfItsOwn() {
        StateStoreCapability state = of("orders", StateStoreCapability.class);
        FileStorageCapability files = of("orders", FileStorageCapability.class);

        in(TenantScope.none(), () -> {
            state.exists("draft:7");
            files.exists("orders/7.pdf");
        });

        assertEquals(List.of("exists platform:orders:draft:7", "exists platform/orders/7.pdf"), calls);
    }

    @Test
    void aCallThatIsHeldToNoSingleTenantHasNoNames() {
        // Its database may reach the rows of several tenants, or of one it only finds or makes underway: names of calls
        // for no tenant would bring those tenants together.
        StateStoreCapability state = of("orders", StateStoreCapability.class);
        LockCapability locks = of("orders", LockCapability.class);
        FileStorageCapability files = of("orders", FileStorageCapability.class);

        for (TenantScope scope : List.of(
                TenantScope.policy(TenantAccessPolicy.FIRST_OWNER_INVITEE_SETUP_FANOUT, "owner@example.com"),
                TenantScope.policy(TenantAccessPolicy.FIRST_OWNER_INVITATION_RESOLUTION, null),
                TenantScope.platformOperation(), new TenantScope.Tenants(Set.of(42L, 43L)))) {
            in(scope, () -> {
                assertThrows(IllegalStateException.class, () -> state.put("draft:7", "a"), scope.toString());
                assertThrows(IllegalStateException.class, () -> locks.tryLock("draft:7"), scope.toString());
                assertThrows(IllegalStateException.class, () -> files.exists("orders/7.pdf"), scope.toString());
            });
        }
        assertEquals(List.of(), calls);
    }

    @Test
    void nothingIsReadOrWrittenOutsideACall() {
        // A plugin's own thread knows no tenant: the keys of all tenants would meet there.
        StateStoreCapability state = of("orders", StateStoreCapability.class);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
            () -> state.get("draft:7", String.class));

        assertTrue(refused.getMessage().contains("in a handler"), refused.getMessage());
        assertEquals(List.of(), calls);
    }

    @Test
    void aLockIsReleasedUnderTheNameItsModuleKnows() {
        LockCapability locks = of("orders", LockCapability.class);

        in(TenantScope.tenant(42L), () -> {
            DistributedLock lock = locks.acquire("draft:7", MINUTE);
            assertEquals("draft:7", lock.getKey());
            calls.clear();
            lock.release();
            lock.close();
            assertEquals(List.of("release", "close"), calls);
            assertThrows(IllegalArgumentException.class, () -> locks.tryLock(" "));
        });
    }

    /** A new operation of a contract, one with a default included, must not pass its name on without the tenant. */
    @Test
    void everyOperationOfTheContractsGoesThroughTheNamespace() {
        for (Class<?> contract : List.of(StateStoreCapability.class, LockCapability.class, FileStorageCapability.class)) {
            Class<?> scoped = of("orders", contract).getClass();
            assertFalse(Proxy.isProxyClass(scoped), contract.getSimpleName());
            for (Method operation : contract.getMethods()) {
                assertTrue(Arrays.stream(scoped.getDeclaredMethods()).anyMatch(own ->
                    own.getName().equals(operation.getName())
                        && Arrays.equals(own.getParameterTypes(), operation.getParameterTypes())),
                    contract.getSimpleName() + "." + operation.getName());
            }
        }
    }

    private <C> C of(String moduleId, Class<C> contract) {
        return TenantNamespace.of(moduleId, contract, recording(contract, calls::add));
    }

    private static void in(TenantScope scope, Runnable work) {
        TenantScopes.within(scope, () -> {
            work.run();
            return null;
        });
    }

    private static <C> C recording(Class<C> contract, Consumer<String> calls) {
        return contract.cast(Proxy.newProxyInstance(contract.getClassLoader(), new Class<?>[] {contract},
            (proxy, method, args) -> {
                StringBuilder call = new StringBuilder(method.getName());
                for (Object argument : args == null ? new Object[0] : args) {
                    if (argument instanceof String text && !text.equals("a")) {
                        call.append(' ').append(text);
                    }
                }
                calls.accept(call.toString());
                Class<?> answer = method.getReturnType();
                return answer == boolean.class ? (Object) Boolean.TRUE : answer == long.class ? (Object) 1L
                    : answer == Optional.class ? Optional.empty() : answer == String.class ? "answer"
                    : answer == InputStream.class ? InputStream.nullInputStream()
                    : answer == DistributedLock.class ? recording(DistributedLock.class, calls) : null;
            }));
    }
}
