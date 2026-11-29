/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.CriteriaBuilder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * A plugin repository declared only with what DATA-024 whitelists: allowed. {@code @Query}'s default query rewriter
 * belongs to {@code @Query}; the clearing update flushes first.
 */
public interface WhitelistedOrders extends Repository<WhitelistedOrder, String> {

    @Query("select o from WhitelistedOrder o where o.status = :status")
    Page<WhitelistedOrder> byStatus(@Param("status") String status, Pageable page);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update WhitelistedOrder o set o.status = :status")
    int closeAll(@Param("status") String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from WhitelistedOrder o where o.id = :id")
    WhitelistedOrder lockById(@Param("id") String id);

    /**
     * The direction a page is sorted in.
     *
     * @return ascending
     */
    default Sort.Direction direction() {
        return Sort.Direction.ASC;
    }

    /**
     * A specification and the Criteria API it is written with.
     *
     * @param builder the criteria builder
     * @return no specification
     */
    default Specification<WhitelistedOrder> open(CriteriaBuilder builder) {
        return null;
    }
}
