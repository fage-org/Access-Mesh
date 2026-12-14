package cn.ac.fage.accessmesh.access.auth.service.impl;

import cn.ac.fage.accessmesh.access.auth.dto.LoginReq;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.security.LoginFailureStore;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.TenantTestSupport;
import cn.ac.fage.accessmesh.access.menu.service.UserMenuQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.dev33.satoken.secure.BCrypt;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.ArrayList;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/**
 * 登录事务边界与登录失败日志（T-ACCESS-164 后口径：租户登录日志表已移除，失败尝试记 WARN）。
 * <p>
 * 锁定：登录全程（锁读、验密、会话创建）处于登录事务内；业务拒绝在各自失败点输出一条
 * {@code LOGIN_FAILED} WARN；提交阶段失败时原异常原样上抛且补一条固定原因的 WARN；
 * 成功登录不输出失败日志。
 * </p>
 */
class LoginTransactionBoundaryTest {
    private final List<String> events = new ArrayList<>();
    private final BoundaryManager manager = new BoundaryManager(events);
    private final UserDomainService users = mock(UserDomainService.class);
    private final TenantDomainService tenants = mock(TenantDomainService.class);
    private final TenantAccessGuard tenantAccess = mock(TenantAccessGuard.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final AuthAppServiceImpl service = new AuthAppServiceImpl(users, mock(UserOrgDomainService.class),
        tenants, tenantAccess, mock(LoginFailureStore.class), redis, mock(UserMenuQueryAppService.class), manager,
        mock(AuthRateLimiter.class));
    private final LoginReq request = new LoginReq(TenantTestSupport.CODE, "boundary-user", "Pass@123", "captcha", "8888", null);

    private void prepare() {
        when(tenants.findByCode(TenantTestSupport.CODE)).thenReturn(TenantTestSupport.activeTenant());
        var user = new SysUser();
        user.setId(9L); user.setTenantId(1L); user.setUsername(request.username());
        user.setPassword("test-hash"); user.setStatus(1); user.setForceResetPwd(false); user.setCredentialVersion(1L);
        when(users.lockValidByUsername(1L, request.username())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return user;
        });

        when(redis.execute(any(DefaultRedisScript.class), anyList())).thenReturn("8888");
    }

    @Test void successfulLoginCommitsWithoutFailureLog() {
        prepare();
        try (var bcrypt = mockStatic(BCrypt.class); var tokens = mockStatic(StpUtil.class);
             var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(true);
            tokens.when(StpUtil::getSession).thenReturn(mock(SaSession.class));
            tokens.when(StpUtil::getTokenSession).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                return mock(SaSession.class);
            });
            tokens.when(StpUtil::getTokenValue).thenReturn("issued-token");
            assertThat(service.login(request).accessToken()).isEqualTo("issued-token");
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).isEmpty();
        }
        assertThat(events).containsExactly("begin", "commit");
    }

    @Test void wrongPasswordRollsBackAndLogsFailureInsideTransaction() {
        prepare();
        try (var bcrypt = mockStatic(BCrypt.class); var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(false);
            assertThatThrownBy(() -> service.login(request)).isInstanceOfSatisfying(BizException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(AccessErrorCode.PASSWORD_INCORRECT.getCode()));
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .startsWith("LOGIN_FAILED tenantId=1 clientId=null username=boundary-user reason=密码错误 clientIp=");
        }
        assertThat(events).containsExactly("begin", "rollback");
    }

    @Test void commitFailureLogsFixedFailureWithoutReplacingOriginalException() {
        prepare();
        var failure = new TransactionSystemException("private transaction detail");
        manager.commitFailure = failure;
        try (var bcrypt = mockStatic(BCrypt.class); var tokens = mockStatic(StpUtil.class);
             var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            bcrypt.when(() -> BCrypt.checkpw(anyString(), anyString())).thenReturn(true);
            tokens.when(StpUtil::getSession).thenReturn(mock(SaSession.class));
            tokens.when(StpUtil::getTokenSession).thenAnswer(call -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                return mock(SaSession.class);
            });
            tokens.when(StpUtil::getTokenValue).thenReturn("issued-token");
            assertThatThrownBy(() -> service.login(request)).isSameAs(failure);
            // 日志只含异常类名，不带事务实现细节消息
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).singleElement().asString()
                .startsWith("LOGIN_FAILED tenantCode=" + TenantTestSupport.CODE
                    + " clientId=null username=boundary-user reason=登录事务未正常完成(TransactionSystemException) clientIp=")
                .doesNotContain("private transaction detail");
        }
        assertThat(events).containsExactly("begin", "commit");
    }

    @Test void existingCallerTransactionIsRejectedBeforeAuthenticationOrLogging() {
        try (var logs = LogCapture.warn(AuthAppServiceImpl.class)) {
            assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> service.login(request)))
                .isInstanceOf(IllegalStateException.class).hasMessage("login must own its transaction boundary");
            assertThat(logs.linesStartingWith("LOGIN_FAILED")).isEmpty();
        }
        verifyNoInteractions(users, tenants, tenantAccess, redis);
    }

    /** 测试应用对事务完成与异常的处理，不模拟持久化；真实连接和行锁由 PG 用例承担。 */
    private static final class BoundaryManager extends AbstractPlatformTransactionManager {
        private final List<String> events;
        private RuntimeException commitFailure;
        BoundaryManager(List<String> events) { this.events = events; }
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { events.add("begin"); }
        @Override protected void doCommit(DefaultTransactionStatus status) {
            events.add("commit");
            if (commitFailure != null) throw commitFailure;
        }
        @Override protected void doRollback(DefaultTransactionStatus status) { events.add("rollback"); }
    }
}
