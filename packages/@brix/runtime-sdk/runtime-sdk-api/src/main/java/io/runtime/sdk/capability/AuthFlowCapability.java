/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.sdk.capability;

import java.util.List;

import io.runtime.sdk.annotation.Since;

/**
 * The platform console's own login, until identity-auth M1 slice 4 replaces it with the hosted login.
 *
 * <p>A platform administrator signs in in two steps: {@link #loginPlatformAdmin(LoginCommand)} checks the password and
 * answers with a short-lived challenge, {@link #mfaVerify(MfaVerifyCommand)} checks the code of the authenticator app
 * and answers with the access token. Failures of both steps count together and lock this login for a while
 * ({@link AuthFlowException#CODE_ACCOUNT_LOCKED}).</p>
 *
 * <p>Everybody else signs in through the hosted login of the identity protocol surface, with authorization code and
 * PKCE: no entry takes a password and returns tokens for a tenant (identity-auth {@code BRX-IA-FLOW-006}, IA-1).</p>
 *
 * <p>{@code platform-auth} implements it, and {@code platform-auth-operational} hands it to platform-admin as the
 * internal contract {@code brix.internal.platform.auth-flow}. It names JDK types only; failures are
 * {@link AuthFlowException}s with a code and a message that is safe to show.</p>
 *
 * @author Brix Platform Team
 * @since 3.2.0
 * @see JwtIssuerCapability
 * @see IdentityAccountCapability
 */
@Since("3.2.0")
public interface AuthFlowCapability {

    /**
     * The first step: checks a platform administrator's password.
     *
     * <p>The implementation validates the credentials, verifies that the identity is an active platform administrator
     * and answers with a challenge for the second step, never with an access token. The right password of somebody who
     * is no platform administrator is answered like a wrong password.</p>
     *
     * @param command login id, password and the caller's address
     * @return {@link LoginStatus#MFA_REQUIRED} with the challenge, or {@link LoginStatus#PASSWORD_MUST_CHANGE}
     * @throws AuthFlowException when credentials are invalid, the identity is no active platform administrator, or too
     *         many failures lock the login
     */
    LoginResult loginPlatformAdmin(LoginCommand command);

    /**
     * The second step: checks the code of the authenticator app against the first step's challenge.
     *
     * <p>A wrong code counts as a failed login like a wrong password; while too many failures lock the login, both
     * steps are refused ({@link AuthFlowException#CODE_ACCOUNT_LOCKED}).</p>
     *
     * @param command the challenge, the code and the caller's address
     * @return {@link LoginStatus#COMPLETE} with the access token
     * @throws AuthFlowException when the challenge or the code is not accepted
     * @since 3.2.1
     */
    LoginResult mfaVerify(MfaVerifyCommand command);

    // ========== 命令记录 ==========

    /**
     * 登录命令。
     *
     * @param loginId  登录标识（邮箱）
     * @param password 明文密码
     * @param clientIp 客户端 IP（可为 {@code null}，用于审计 / 风控）
     */
    record LoginCommand(String loginId, String password, String clientIp) {}

    /**
     * MFA 验证命令。
     *
     * @param challengeToken 登录第一步颁发的短命挑战令牌
     * @param otpCode        6 位 TOTP / HOTP 验证码
     * @param clientIp       客户端 IP（可为 {@code null}，用于审计 / 风控）
     */
    record MfaVerifyCommand(String challengeToken, String otpCode, String clientIp) {}

    // ========== 结果 ==========

    /**
     * 登录结果状态。
     */
    enum LoginStatus {
        /** 登录完成，{@code accessToken} 有效。 */
        COMPLETE,
        /**
         * 必须先改密码（Bootstrap / 管理员重置场景）：没有任何令牌，这次登录到此为止。
         * @since 3.2.1
         */
        PASSWORD_MUST_CHANGE,
        /**
         * 需要完成 MFA 二次验证（A1 — admin 启用 MFA 时）。
         * {@code identityToken} 作为 MFA 挑战令牌传递，客户端调用 {@link AuthFlowCapability#mfaVerify}。
         * @since 3.2.1
         */
        MFA_REQUIRED
    }

    /**
     * 登录结果统一记录。
     *
     * <p>根据 {@link #status()} 分支取值。</p>
     *
     * @param status              登录状态
     * @param accessToken         Access Token（COMPLETE 时有效）
     * @param expiresIn           有效期（秒）：COMPLETE 时是 Access Token 的，MFA_REQUIRED 时是挑战令牌的
     * @param identityToken       第二步用的挑战令牌（MFA_REQUIRED 时有效）
     * @param identityId          身份 ID
     * @param displayName         显示名称（可为 {@code null}）
     * @param email               邮箱
     * @param primaryRole         主角色（首项）
     * @param roles               角色列表
     * @param permissions         权限列表
     * @param mustChangePassword  是否要求改密
     * @param mfaRequired         是否要求 MFA
     */
    record LoginResult(
            LoginStatus status,
            String accessToken,
            Long expiresIn,
            String identityToken,
            Long identityId,
            String displayName,
            String email,
            String primaryRole,
            List<String> roles,
            List<String> permissions,
            boolean mustChangePassword,
            boolean mfaRequired
    ) {}

    // ========== 异常 ==========

    /**
     * 认证流程异常 — 承载机器可读错误码 + 安全可读消息。
     *
     * <p>错误码遵循 {@code AUTH_xxx} 命名，Layer 2C 实现负责映射 HTTP 状态码。</p>
     *
     * @since 3.2.0
     */
    final class AuthFlowException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** 错误码常量：凭证无效（用户名 / 密码错误，统一返回避免账号枚举）。 */
        public static final String CODE_INVALID_CREDENTIALS = "AUTH_INVALID_CREDENTIALS";
        /** 错误码常量：账户被禁用 / 状态非 ACTIVE。 */
        public static final String CODE_ACCOUNT_DISABLED = "AUTH_ACCOUNT_DISABLED";
        /** 错误码常量：平台登录因连续失败被临时锁定；账户本身和别的登录入口不受影响。 */
        public static final String CODE_ACCOUNT_LOCKED = "AUTH_ACCOUNT_LOCKED";
        /** 错误码常量：身份存在但尚未完成 setup，不能走标准登录。 */
        public static final String CODE_PENDING_SETUP = "AUTH_PENDING_SETUP";
        /** 错误码常量：这个 Host 查不了动态码（缺少校验能力或配置）。 */
        public static final String CODE_CAPABILITY_UNAVAILABLE = "AUTH_CAPABILITY_UNAVAILABLE";
        /** 错误码常量：MFA 验证失败（OTP 码错误 / 令牌过期）。 */
        public static final String CODE_MFA_REQUIRED = "AUTH_MFA_REQUIRED";
        /** 错误码常量：账户要求 MFA 但尚未完成 MFA 注册 — 需先完成 MFA 设置。 */
        public static final String CODE_MFA_SETUP_REQUIRED = "AUTH_MFA_SETUP_REQUIRED";

        private final String errorCode;

        public AuthFlowException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode;
        }

        /** 返回机器可读错误码。 */
        public String getErrorCode() {
            return errorCode;
        }
    }
}
