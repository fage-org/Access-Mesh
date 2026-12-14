package cn.ac.fage.accessmesh.access.auth.service;

import cn.ac.fage.accessmesh.access.auth.dto.PlatformLoginReq;
import cn.ac.fage.accessmesh.access.auth.dto.PlatformLoginResp;
import cn.ac.fage.accessmesh.access.auth.entity.PlatformAccount;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitedException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitUnavailableException;
import cn.ac.fage.accessmesh.access.auth.security.LoginFailureStore;
import cn.ac.fage.accessmesh.access.auth.security.PlatformAccountGuard;
import cn.ac.fage.accessmesh.access.auth.security.PlatformSessionService;
import cn.ac.fage.accessmesh.access.auth.service.domain.PlatformAccountDomainService;
import cn.ac.fage.accessmesh.access.auth.service.impl.PlatformAuthAppServiceImpl;
import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.dev33.satoken.secure.BCrypt;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 平台登录的校验顺序（T-ACCESS-182）：限流 → 验证码 → 临时锁定 → 账号加载与验密 → 停用。
 * <p>
 * 锁住三条：锁定期内不加载账号、不执行 BCrypt（阻断对已锁定账号的验密 CPU 消耗），错误密码同样 10004
 * 且不累加计数；未锁定时维持「计数 + 同码 10005」与「停用只在密码正确后披露」；限流拒绝与限流不可用
 * 都发生在验证码消费之前，不进入登录编排，也不写平台失败审计。
 * </p>
 */
class PlatformLoginLockTest {

    private static final String USERNAME = "root-op";
    private static final String PASSWORD = "Root-pass123";

    private final PlatformAccountDomainService accounts = mock(PlatformAccountDomainService.class);
    private final PlatformAccountGuard guard = mock(PlatformAccountGuard.class);
    private final PlatformSessionService sessions = mock(PlatformSessionService.class);
    private final PlatformAuditDomainService audit = mock(PlatformAuditDomainService.class);
    private final LoginFailureStore failures = mock(LoginFailureStore.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final AuthRateLimiter rateLimiter = mock(AuthRateLimiter.class);
    private final PlatformAuthAppServiceImpl service = new PlatformAuthAppServiceImpl(accounts, guard, sessions,
        audit, failures, redis, mock(AuthAppService.class), rateLimiter);

    private final PlatformLoginReq wrongPassword = new PlatformLoginReq(USERNAME, "Wrong-pass123", "cap-1", "8888");
    private final PlatformLoginReq correctPassword = new PlatformLoginReq(USERNAME, PASSWORD, "cap-1", "8888");

    private void captchaPasses() {
        when(redis.execute(any(DefaultRedisScript.class), anyList())).thenReturn("8888");
    }

    private void existingAccount(int status) {
        PlatformAccount account = new PlatformAccount();
        account.setId(5L);
        account.setUsername(USERNAME);
        account.setPassword("stored-hash");
        account.setStatus(status);
        account.setForceResetPwd(false);
        account.setCredentialVersion(1L);
        when(accounts.findByUsername(USERNAME)).thenReturn(account);
    }

    private int rejectionCode(PlatformLoginReq request) {
        return catchThrowableOfType(() -> service.login(request), BizException.class).getErrorCode();
    }

    @Test
    void shouldRejectLockedAccountBeforeLoadingItOrVerifyingPassword() {
        captchaPasses();
        when(failures.isPlatformLocked(USERNAME)).thenReturn(true);

        try (var bcrypt = mockStatic(BCrypt.class)) {
            // 锁定期内密码正确与否都是 10004：锁定判定不看密码，也不披露账号是否存在
            assertThat(rejectionCode(wrongPassword)).isEqualTo(AccessErrorCode.USER_LOCKED.getCode());
            assertThat(rejectionCode(correctPassword)).isEqualTo(AccessErrorCode.USER_LOCKED.getCode());
            bcrypt.verifyNoInteractions();
        }
        verify(accounts, never()).findByUsername(anyString());
        // 前置拦截的请求不再累加计数，锁定不会被持续尝试无限延长
        verify(failures, never()).recordPlatformFailure(anyString());
    }

    @Test
    void shouldAuditLockedRejectionAsLoginFailure() {
        captchaPasses();
        when(failures.isPlatformLocked(USERNAME)).thenReturn(true);

        rejectionCode(wrongPassword);

        verify(audit).record(isNull(), isNull(), eq("platform_login"), eq(USERNAME), eq("PLATFORM_LOGIN"),
            eq("FAILURE"), eq("平台登录失败(code=" + AccessErrorCode.USER_LOCKED.getCode() + ")"));
    }

    @Test
    void shouldCountFailureAndReportPasswordIncorrect_whenAccountIsNotLocked() {
        captchaPasses();
        existingAccount(1);

        try (var bcrypt = mockStatic(BCrypt.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(false);

            assertThat(rejectionCode(wrongPassword)).isEqualTo(AccessErrorCode.PASSWORD_INCORRECT.getCode());

            bcrypt.verify(() -> BCrypt.checkpw("Wrong-pass123", "stored-hash"));
        }
        verify(failures).recordPlatformFailure(USERNAME);
    }

    @Test
    void shouldReportTemporaryLockBeforeDisabledStatus() {
        captchaPasses();
        when(failures.isPlatformLocked(USERNAME)).thenReturn(true);

        // 既停用又锁定：先返回锁定（10004），锁过期后才披露停用
        assertThat(rejectionCode(correctPassword)).isEqualTo(AccessErrorCode.USER_LOCKED.getCode());
        verify(accounts, never()).findByUsername(anyString());
    }

    @Test
    void shouldDiscloseDisabledStatusOnlyAfterCorrectPassword_whenAccountIsNotLocked() {
        captchaPasses();
        existingAccount(0);

        try (var bcrypt = mockStatic(BCrypt.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(false, true);

            assertThat(rejectionCode(wrongPassword)).isEqualTo(AccessErrorCode.PASSWORD_INCORRECT.getCode());
            assertThat(rejectionCode(correctPassword)).isEqualTo(AccessErrorCode.USER_DISABLED.getCode());
        }
        verify(sessions, never()).issue(any());
    }

    @Test
    void shouldIssueSessionAndClearFailures_whenUnlockedWithCorrectPassword() {
        captchaPasses();
        existingAccount(1);
        when(sessions.issue(any())).thenReturn("token-1");
        when(sessions.expiresIn("token-1")).thenReturn(7200L);

        PlatformLoginResp response;

        try (var bcrypt = mockStatic(BCrypt.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(true);
            response = service.login(correctPassword);
        }

        assertThat(response.accessToken()).isEqualTo("token-1");
        verify(failures).clearPlatform(USERNAME);
    }

    @Test
    void shouldRateLimitBeforeCaptchaAccountLookupAndPassword() {
        doThrow(new AuthRateLimitedException(9)).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.PLATFORM_LOGIN), any(), eq(USERNAME));

        assertThatThrownBy(() -> service.login(correctPassword)).isInstanceOf(AuthRateLimitedException.class);

        // 验证码未被消费、账号未加载、计数未动，也不写平台失败审计（超限请求没有进入登录编排）
        verifyNoInteractions(redis, accounts, failures, audit);
    }

    @Test
    void shouldFailClosedBeforeTheLoginFlow_whenRateLimitStateIsUnavailable() {
        doThrow(new AuthRateLimitUnavailableException(new IllegalStateException("redis down"))).when(rateLimiter)
            .check(eq(AuthRateLimiter.Scene.PLATFORM_LOGIN), any(), eq(USERNAME));

        assertThatThrownBy(() -> service.login(correctPassword))
            .isInstanceOf(AuthRateLimitUnavailableException.class);

        verifyNoInteractions(redis, accounts, failures, audit);
    }
}
