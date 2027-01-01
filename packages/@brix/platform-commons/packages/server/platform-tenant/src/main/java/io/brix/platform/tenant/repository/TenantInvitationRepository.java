/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.tenant.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.brix.platform.tenant.entity.TenantInvitation;
import io.brix.platform.tenant.enums.InvitationPurpose;
import io.brix.platform.tenant.enums.InvitationStatus;
import jakarta.persistence.LockModeType;

/**
 * Repository for tenant invitation records owned by {@code platform-tenant}.
 *
 * <p>A flow locks the invitation before its tenant, and the tenant before the installation quota (multi-tenant §5.7);
 * a flow that holds the tenant already only reads the invitation.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 */
public interface TenantInvitationRepository extends JpaRepository<TenantInvitation, Long> {

    /** Locks one invitation, as whoever held it before has left it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM TenantInvitation i WHERE i.id = :id")
    Optional<TenantInvitation> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM TenantInvitation i WHERE i.tokenHash = :tokenHash")
    Optional<TenantInvitation> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    /** Reads an invitation by its token without locking it, for showing it before acceptance. */
    @Query("SELECT i FROM TenantInvitation i WHERE i.tokenHash = :tokenHash")
    Optional<TenantInvitation> findByTokenHash(@Param("tokenHash") String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i FROM TenantInvitation i
            WHERE i.tenantId = :tenantId
              AND i.invitationPurpose = :purpose
              AND i.status = :status
            ORDER BY i.createdAt DESC
            """)
    java.util.List<TenantInvitation> findLatestByTenantAndPurposeForUpdate(
            @Param("tenantId") Long tenantId,
            @Param("purpose") InvitationPurpose purpose,
            @Param("status") InvitationStatus status,
            Pageable pageable);

    /** Whether the tenant has an invitation of this purpose in this state, read without locking it. */
    boolean existsByTenantIdAndInvitationPurposeAndStatus(
            Long tenantId,
            InvitationPurpose invitationPurpose,
            InvitationStatus status);

    @Query("""
            SELECT i FROM TenantInvitation i
            WHERE i.tenantId = :tenantId
              AND i.invitationPurpose = :purpose
            ORDER BY i.createdAt DESC
            """)
    java.util.List<TenantInvitation> findLatestByTenantAndPurpose(
            @Param("tenantId") Long tenantId,
            @Param("purpose") InvitationPurpose purpose,
            Pageable pageable);

    /**
     * Locks every open invitation of an address, of first owners and of later members, its link expired or not. In one
     * order, so that two deliveries for one address end in no deadlock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i FROM TenantInvitation i
            WHERE i.inviteeEmail = :inviteeEmail
              AND i.status = 'PENDING'
            ORDER BY i.id
            """)
    java.util.List<TenantInvitation> findPendingByInviteeEmailForUpdate(@Param("inviteeEmail") String inviteeEmail);

    /** Locks an invitation that the tenant's own staff has sent; neither another tenant's nor the first owner's. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i FROM TenantInvitation i
            WHERE i.id = :id
              AND i.tenantId = :tenantId
              AND i.invitationPurpose = 'TENANT_MEMBER'
            """)
    Optional<TenantInvitation> findMemberInvitationForUpdate(@Param("tenantId") Long tenantId, @Param("id") Long id);

    /** Locks the open invitation that the tenant's own staff has sent to the address, its link expired or not. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT i FROM TenantInvitation i
            WHERE i.tenantId = :tenantId
              AND i.inviteeEmail = :inviteeEmail
              AND i.invitationPurpose = 'TENANT_MEMBER'
              AND i.status = 'PENDING'
            """)
    Optional<TenantInvitation> findPendingMemberInvitationForUpdate(
            @Param("tenantId") Long tenantId,
            @Param("inviteeEmail") String inviteeEmail);

    /** One page of a tenant's invitations of a purpose in a state. */
    Page<TenantInvitation> findByTenantIdAndInvitationPurposeAndStatus(
            Long tenantId,
            InvitationPurpose invitationPurpose,
            InvitationStatus status,
            Pageable pageable);
}
