/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.capability;

import java.io.InputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import io.runtime.orchestrator.persistence.TenantScope;
import io.runtime.orchestrator.persistence.TenantScopes;
import io.runtime.sdk.capability.DistributedLock;
import io.runtime.sdk.capability.FileStorageCapability;
import io.runtime.sdk.capability.LockCapability;
import io.runtime.sdk.capability.StateStoreCapability;

/**
 * Puts the tenant before every name a module gives in a store that all tenants share: the key of a value, the name of a
 * lock and the path of a file (multi-tenant §10, T-14). The tenant is the one the module's tables are held to in the
 * same call, so a module never names it and cannot reach another tenant's by leaving it out.
 *
 * <p>Keys and locks are a module's own: its ID follows the tenant. A path is the same for every module of the tenant,
 * for an event may carry the path of a file that its subscribers read (root BRX-RS-MESSAGE-034); it starts with the ID
 * of the one module that writes the file (root BRX-RS-DATA-001, BRX-RS-DATA-002).</p>
 *
 * <p>A call for no tenant, such as a task's or an anonymous caller's, has a namespace of its own. Nothing is read or
 * written in a call that is held to no single tenant, one under a cross-tenant policy, or outside a call.</p>
 */
public final class TenantNamespace {

    private static final String NO_TENANT = "platform";

    private TenantNamespace() {
    }

    /**
     * Returns whether a capability holds names that belong to a tenant.
     *
     * @param type the capability's contract
     * @return true for the state store, the locks and the file storage
     */
    public static boolean holdsNames(Class<?> type) {
        return type == StateStoreCapability.class || type == LockCapability.class || type == FileStorageCapability.class;
    }

    /**
     * Returns the capability a module gets.
     *
     * @param moduleId the module
     * @param type the capability's contract
     * @param capability the host's capability
     * @param <C> the contract
     * @return the capability within the tenant of each call, or {@code capability} itself when it holds no names
     */
    public static <C> C of(String moduleId, Class<C> type, C capability) {
        Objects.requireNonNull(moduleId, "moduleId must not be null");
        if (type == StateStoreCapability.class) {
            return type.cast(new Values(moduleId, (StateStoreCapability) capability));
        }
        if (type == LockCapability.class) {
            return type.cast(new Locks(moduleId, (LockCapability) capability));
        }
        if (type == FileStorageCapability.class) {
            return type.cast(new Files(moduleId, (FileStorageCapability) capability));
        }
        return capability;
    }

    private static String tenant() {
        TenantScope scope = TenantScopes.current().orElseThrow(() -> new IllegalStateException(
            "Keys, locks and files belong to the tenant of a call: use them in a handler, not at a plugin's start, in "
                + "health() or in a thread of its own"));
        if (scope == TenantScope.none()) {
            return NO_TENANT;
        }
        if (scope instanceof TenantScope.Tenants tenants && tenants.tenantIds().size() == 1) {
            return String.valueOf(tenants.tenantIds().iterator().next());
        }
        throw new IllegalStateException(
            "A key, a lock or a file belongs to one tenant, and this call is not held to one: it runs under a cross-tenant "
                + "policy or as a platform operation");
    }

    private static String key(String moduleId, String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("A key must not be blank");
        }
        return tenant() + ":" + moduleId + ":" + key;
    }

    /** A file that a module reads: its own, or another module's whose path an event brought. */
    private static String path(String path) {
        if (path == null || path.indexOf('\\') >= 0 || Arrays.stream(path.split("/", -1)).map(String::strip)
                .anyMatch(name -> name.isEmpty() || name.equals(".") || name.equals(".."))) {
            throw new IllegalArgumentException(
                "A file's path is names between slashes, such as my-plugin/reports/7.pdf, without '.' and '..'");
        }
        return tenant() + "/" + path;
    }

    /** A file that a module writes or deletes. */
    private static String path(String moduleId, String path) {
        String own = path(path);
        if (!path.startsWith(moduleId + "/")) {
            throw new IllegalArgumentException("A plugin writes only the files below its own ID: " + moduleId + "/");
        }
        return own;
    }

    private record Values(String moduleId, StateStoreCapability host) implements StateStoreCapability {

        @Override
        public <T> Optional<T> get(String key, Class<T> type) {
            return host.get(key(moduleId, key), type);
        }

        @Override
        public void put(String key, Object value) {
            host.put(key(moduleId, key), value);
        }

        @Override
        public void put(String key, Object value, Duration ttl) {
            host.put(key(moduleId, key), value, ttl);
        }

        @Override
        public void remove(String key) {
            host.remove(key(moduleId, key));
        }

        @Override
        public boolean exists(String key) {
            return host.exists(key(moduleId, key));
        }

        @Override
        public <T> Optional<T> getAndRemove(String key, Class<T> type) {
            return host.getAndRemove(key(moduleId, key), type);
        }

        @Override
        public boolean putIfAbsent(String key, Object value, Duration ttl) {
            return host.putIfAbsent(key(moduleId, key), value, ttl);
        }
    }

    private record Locks(String moduleId, LockCapability host) implements LockCapability {

        @Override
        public DistributedLock acquire(String key, Duration timeout) {
            return new Held(key, host.acquire(key(moduleId, key), timeout));
        }

        @Override
        public boolean tryLock(String key) {
            return host.tryLock(key(moduleId, key));
        }

        @Override
        public boolean tryLock(String key, long waitTime, TimeUnit unit) {
            return host.tryLock(key(moduleId, key), waitTime, unit);
        }

        @Override
        public void unlock(String key) {
            host.unlock(key(moduleId, key));
        }

        @Override
        public boolean isLocked(String key) {
            return host.isLocked(key(moduleId, key));
        }

        @Override
        public boolean isHeldByCurrentThread(String key) {
            return host.isHeldByCurrentThread(key(moduleId, key));
        }
    }

    /** A lock under the name its module knows, which it may hand to {@link LockCapability#unlock}. */
    private record Held(String getKey, DistributedLock host) implements DistributedLock {

        @Override
        public boolean isLocked() {
            return host.isLocked();
        }

        @Override
        public void release() {
            host.release();
        }

        @Override
        public void close() {
            host.close();
        }
    }

    private record Files(String moduleId, FileStorageCapability host) implements FileStorageCapability {

        @Override
        public String upload(String storagePath, InputStream inputStream, String contentType, long fileSize) {
            host.upload(path(moduleId, storagePath), inputStream, contentType, fileSize);
            return storagePath;
        }

        @Override
        public InputStream download(String storagePath) {
            return host.download(path(storagePath));
        }

        @Override
        public void delete(String storagePath) {
            host.delete(path(moduleId, storagePath));
        }

        @Override
        public boolean exists(String storagePath) {
            return host.exists(path(storagePath));
        }

        @Override
        public String generateSignedUrl(String storagePath, Duration expiration) {
            return host.generateSignedUrl(path(storagePath), expiration);
        }

        @Override
        public String generateSignedUrl(String storagePath) {
            return host.generateSignedUrl(path(storagePath));
        }

        @Override
        public String generatePresignedUploadUrl(String storagePath, Duration expiration) {
            return host.generatePresignedUploadUrl(path(moduleId, storagePath), expiration);
        }

        @Override
        public String generatePresignedUploadUrl(String storagePath) {
            return host.generatePresignedUploadUrl(path(moduleId, storagePath));
        }

        @Override
        public String getStorageType() {
            return host.getStorageType();
        }

        @Override
        public void copy(String sourcePath, String targetPath) {
            host.copy(path(sourcePath), path(moduleId, targetPath));
        }

        @Override
        public long getFileSize(String storagePath) {
            return host.getFileSize(path(storagePath));
        }
    }
}
