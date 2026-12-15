package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.Set;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT_PRINCIPAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 同意提交的外层包装（T-ACCESS-183）：按 state 对等待同意的授权记录加行锁，框架的同意提供器在锁内执行。
 */
@ExtendWith(MockitoExtension.class)
class TenantConsentAuthenticationProviderTest {

    private static final String STATE = "state-1";

    @Mock
    private TenantOAuth2AuthorizationService authorizations;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private AuthenticationProvider delegate;

    private TenantConsentAuthenticationProvider provider;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        this.provider = new TenantConsentAuthenticationProvider(this.delegate,
                new AuthorizationRowLock(this.authorizations, this.transactionManager));
    }

    @Test
    @DisplayName("同意提交：开事务 → 按 state 锁住等待同意的授权记录 → 执行框架的同意提供器 → 提交")
    void consentSubmitLocksThePendingAuthorizationByState() {
        var request = consentRequest();
        var approved = consentRequest();
        when(authorizations.lockByToken(STATE, TenantConsentAuthenticationProvider.STATE))
            .thenReturn(OAuth2TestFixtures.withoutFacts());
        when(delegate.authenticate(request)).thenReturn(approved);

        assertThat(this.provider.authenticate(request)).isSameAs(approved);

        InOrder order = inOrder(transactionManager, authorizations, delegate);
        order.verify(transactionManager).getTransaction(any());
        order.verify(authorizations).lockByToken(STATE, TenantConsentAuthenticationProvider.STATE);
        order.verify(delegate).authenticate(request);
        order.verify(transactionManager).commit(any());
    }

    @Test
    @DisplayName("state 已经用掉（查不到等待同意的授权记录）：同样交给框架，由它按 invalid_request 拒绝")
    void consumedStateIsLeftToTheFramework() {
        var request = consentRequest();
        var rejected = new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST));
        when(authorizations.lockByToken(STATE, TenantConsentAuthenticationProvider.STATE)).thenReturn(null);
        when(delegate.authenticate(request)).thenThrow(rejected);

        assertThatThrownBy(() -> this.provider.authenticate(request)).isSameAs(rejected);

        verify(transactionManager).rollback(any());
    }

    @Test
    @DisplayName("只认同意提交这一种认证请求")
    void supportsOnlyConsentSubmissions() {
        assertThat(this.provider.supports(OAuth2AuthorizationConsentAuthenticationToken.class)).isTrue();
        assertThat(this.provider.supports(Authentication.class)).isFalse();
    }

    private static OAuth2AuthorizationConsentAuthenticationToken consentRequest() {
        return new OAuth2AuthorizationConsentAuthenticationToken("/oauth2/acme/authorize", "app", CLIENT_PRINCIPAL,
                STATE, Set.of("profile"), null);
    }
}
