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
package io.brix.platform.identity.repository;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.brix.platform.identity.entity.SetupToken;

/** Repository for one-time setup tokens. */
public interface SetupTokenRepository extends JpaRepository<SetupToken, Long> {

    Optional<SetupToken> findByTokenHash(String tokenHash);

    /**
     * Whose token it is. Whoever locks a token of a platform administrator locks that identity first: setups and their
     * starts use up the other tokens of the person as well, so they take their turns at the identity. The end of the
     * bootstrap is the exception, see {@link #useUpOfOthers}.
     */
    @Query("SELECT t.identityId FROM PlatformIdentitySetupToken t WHERE t.tokenHash = :tokenHash")
    Optional<Long> findIdentityIdByTokenHash(@Param("tokenHash") String tokenHash);

    /** The token row locked for the rest of the transaction, so one setup completes only once. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM PlatformIdentitySetupToken t WHERE t.tokenHash = :tokenHash")
    Optional<SetupToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    /**
     * Uses up every link of a person that still works and is for one of these purposes. A token that the caller has
     * read keeps its old values.
     *
     * @return how many there were
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlatformIdentitySetupToken t SET t.usedAt = :usedAt, t.updatedAt = :usedAt "
            + "WHERE t.identityId = :identityId AND t.purpose IN :purposes AND t.usedAt IS NULL")
    int useUp(@Param("identityId") Long identityId,
              @Param("purposes") Collection<String> purposes,
              @Param("usedAt") OffsetDateTime usedAt);

    /**
     * Uses up every link for this purpose that still works, but for those of one person. It takes them without the
     * identities that they belong to: the caller has the row of the bootstrap, and nobody who has one of these links
     * waits for anything else that the caller has.
     *
     * @return how many there were
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE PlatformIdentitySetupToken t SET t.usedAt = :usedAt, t.updatedAt = :usedAt "
            + "WHERE t.identityId <> :identityId AND t.purpose = :purpose AND t.usedAt IS NULL")
    int useUpOfOthers(@Param("identityId") Long identityId,
                      @Param("purpose") String purpose,
                      @Param("usedAt") OffsetDateTime usedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PlatformIdentitySetupToken t SET t.usedAt = :usedAt, t.updatedAt = :usedAt "
            + "WHERE t.identityId = :identityId AND t.purpose = :purpose AND t.usedAt IS NULL")
    int markActiveTokensUsed(@Param("identityId") Long identityId,
                             @Param("purpose") String purpose,
                             @Param("usedAt") OffsetDateTime usedAt);
}
