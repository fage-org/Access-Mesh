package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CODE;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.REFRESH_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.delegation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 授权记录的行锁事务（T-ACCESS-183）：先开事务再加锁，等锁超时按 {@code temporarily_unavailable} 应答并回滚。
 */
@ExtendWith(MockitoExtension.class)
class AuthorizationRowLockTest {

    private static final OAuth2TokenType CODE_TYPE = new OAuth2TokenType("code");

    @Mock
    private TenantOAuth2AuthorizationService authorizations;

    @Mock
    private PlatformTransactionManager transactionManager;

    private AuthorizationRowLock rowLock() {
        return new AuthorizationRowLock(authorizations, transactionManager);
    }

    @Test
    @DisplayName("正常路径：事务内加锁后执行，结果原样返回，事务提交")
    void locksInsideTransactionAndCommits() {
        var status = new SimpleTransactionStatus();
        var authorization = delegation();
        when(transactionManager.getTransaction(any())).thenReturn(status);
        when(authorizations.lockByToken(REFRESH_TOKEN, null)).thenReturn(authorization);

        OAuth2Authorization locked = rowLock().withLock(REFRESH_TOKEN, null, current -> current);
        assertThat(locked).isSameAs(authorization);

        InOrder order = inOrder(transactionManager, authorizations);
        order.verify(transactionManager).getTransaction(any());
        order.verify(authorizations).lockByToken(REFRESH_TOKEN, null);
        order.verify(transactionManager).commit(status);
    }

    @Test
    @DisplayName("等锁超时：回 temporarily_unavailable，事务回滚")
    void lockWaitTimeoutIsTemporarilyUnavailable() {
        var status = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any())).thenReturn(status);
        when(authorizations.lockByToken(CODE, CODE_TYPE)).thenThrow(new QueryTimeoutException("canceling statement"));

        assertThatThrownBy(() -> rowLock().withLock(CODE, CODE_TYPE, current -> current))
                .isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(thrown -> assertThat(((OAuth2AuthenticationException) thrown).getError().getErrorCode())
                        .isEqualTo(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
        verify(transactionManager).rollback(status);
        verify(transactionManager, never()).commit(any());
    }

    @Test
    @DisplayName("其它失败原样抛出并回滚，不提交")
    void otherFailuresRollBack() {
        var status = new SimpleTransactionStatus();
        when(transactionManager.getTransaction(any())).thenReturn(status);
        when(authorizations.lockByToken(REFRESH_TOKEN, null)).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> rowLock().withLock(REFRESH_TOKEN, null, current -> current))
                .isInstanceOf(IllegalStateException.class).hasMessage("boom");
        verify(transactionManager).rollback(status);
        verify(transactionManager, never()).commit(any());
    }
}
