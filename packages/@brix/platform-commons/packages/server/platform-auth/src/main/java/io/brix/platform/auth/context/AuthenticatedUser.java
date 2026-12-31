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
package io.brix.platform.auth.context;

import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.brix.platform.auth.enums.TokenRole;
import io.brix.platform.auth.enums.TokenType;

/**
 * Authenticated User Information
 * <p>
 * User context information parsed from JWT Token.
 * Supports B2B2C dual-track authentication: Actor (B-side) and Subject (C-side).
 * </p>
 *
 * <h3>Phase 2 — 双轨认证扩展</h3>
 * <ul>
 *   <li>{@link #memberId} / {@link #memberType} — Actor Token (B 端，mid/mtype)</li>
 *   <li>{@link #principalId} / {@link #principalType} — Subject Token (C 端，pid/ptype)</li>
 *   <li>{@link #tokenRole} — actor、subject、platform-admin 或 bootstrap，身份令牌没有；mid 与 pid 互斥</li>
 *   <li>{@link #tokenType} — 见 {@link TokenType}</li>
 *   <li>{@link #allowedActions} — Identity Token 的操作白名单</li>
 * </ul>
 *
 * @author Brix Platform Authors Platform Team
 * @version 2.0.0
 */
public class AuthenticatedUser implements Serializable {

    private static final long serialVersionUID = 2L;

    /**
     * User ID (sub claim — identity_id or profile_id)
     */
    private String userId;

    /**
     * Tenant ID (tid claim)
     */
    private String tenantId;

    /**
     * Username
     */
    private String username;

    /**
     * Email address
     */
    private String email;

    /**
     * Token version number, used for forced invalidation
     */
    private Long tokenVersion;

    /** JWT ID (jti claim). */
    private String jti;

    /** Token scope claim, used by Bootstrap Setup tokens. */
    private String scope;

    /**
     * Permission list (Immutable Permission ID)
     */
    private List<String> permissions = new ArrayList<>();

    // ========== Phase 2 — B2B2C 双轨扩展字段 ==========

    /**
     * Member ID (mid claim) — Actor (B 端) 身份标识。
     *
     * <p>来自 {@code sys_tenant_member.id}。与 {@link #principalId} 互斥。
     */
    private String memberId;

    /**
     * Member Type (mtype claim) — Actor 的成员类型。
     *
     * <p>取值：OWNER / ADMIN / MEMBER。仅当 {@link #memberId} 非空时有效。
     */
    private String memberType;

    /**
     * Principal ID (pid claim) — Subject (C 端) 身份标识。
     *
     * <p>来自 {@code sys_tenant_principal.id}。与 {@link #memberId} 互斥。
     */
    private String principalId;

    /**
     * Principal Type (ptype claim) — Subject 的主体类型。
     *
     * <p>取值：CUSTOMER / GUEST。仅当 {@link #principalId} 非空时有效。
     */
    private String principalType;

    /**
     * Token 角色类型 (role claim) — actor、subject、platform-admin 或 bootstrap。
     *
     * <p>标识当前 Token 的双轨身份类型。身份令牌不写角色，这里是 {@code null}（收敛清单 45m-1）。
     */
    private TokenRole tokenRole;

    /**
     * Token 类型 (token_type claim)。
     */
    private TokenType tokenType;

    /**
     * 允许的操作列表 (allowed_actions claim)。
     *
     * <p>仅 Identity Token 使用，限制能用它做什么
     * （例如 "first_owner_accept"）。
     */
    private List<String> allowedActions = new ArrayList<>();

    /** How strongly the caller was authenticated (acr claim); {@code null} when the token does not say. */
    private String acr;

    /**
     * When the caller proved who they are (auth_time claim), which renewing a session does not change; {@code null}
     * when the token does not say.
     */
    private Instant authTime;

    // ========== Getters & Setters ==========

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public Long getTokenVersion() {
        return tokenVersion;
    }

    public void setTokenVersion(Long tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    public String getJti() {
        return jti;
    }

    public void setJti(String jti) {
        this.jti = jti;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public List<String> getPermissions() {
        return permissions;
    }

    public void setPermissions(List<String> permissions) {
        this.permissions = permissions != null ? permissions : new ArrayList<>();
    }

    // ========== Phase 2 — 双轨 Getters & Setters ==========

    public String getMemberId() {
        return memberId;
    }

    public void setMemberId(String memberId) {
        this.memberId = memberId;
    }

    public String getMemberType() {
        return memberType;
    }

    public void setMemberType(String memberType) {
        this.memberType = memberType;
    }

    public String getPrincipalId() {
        return principalId;
    }

    public void setPrincipalId(String principalId) {
        this.principalId = principalId;
    }

    public String getPrincipalType() {
        return principalType;
    }

    public void setPrincipalType(String principalType) {
        this.principalType = principalType;
    }

    public TokenRole getTokenRole() {
        return tokenRole;
    }

    public void setTokenRole(TokenRole tokenRole) {
        this.tokenRole = tokenRole;
    }

    public TokenType getTokenType() {
        return tokenType;
    }

    public void setTokenType(TokenType tokenType) {
        this.tokenType = tokenType;
    }

    public List<String> getAllowedActions() {
        return allowedActions;
    }

    public void setAllowedActions(List<String> allowedActions) {
        this.allowedActions = allowedActions != null ? allowedActions : new ArrayList<>();
    }

    public String getAcr() {
        return acr;
    }

    public void setAcr(String acr) {
        this.acr = acr;
    }

    public Instant getAuthTime() {
        return authTime;
    }

    public void setAuthTime(Instant authTime) {
        this.authTime = authTime;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        AuthenticatedUser that = (AuthenticatedUser) o;
        return Objects.equals(userId, that.userId) && 
               Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, tenantId);
    }

    @Override
    public String toString() {
        return "AuthenticatedUser{" +
                "userId='" + userId + '\'' +
                ", tenantId='" + tenantId + '\'' +
                ", username='" + username + '\'' +
                ", tokenRole=" + tokenRole +
                ", memberId='" + memberId + '\'' +
                ", principalId='" + principalId + '\'' +
                '}';
    }
}
