package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT_PRINCIPAL;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CODE;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.OTHER_CLIENT_PRINCIPAL;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.REFRESH_TOKEN;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.consumedCode;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.delegation;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.withoutFacts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 授权码兑换与刷新令牌的外层包装（T-ACCESS-183）：重放、别的客户端使用、事实失效、状态无法判定各条拒绝路径
 * 的处置（作废令牌 / 删除授权记录 / 不动数据），以及刷新成功后作废被换下的访问令牌。
 */
@ExtendWith(MockitoExtension.class)
class TenantGrantAuthenticationProviderTest {

    private static final OAuth2TokenType CODE_TYPE = new OAuth2TokenType("code");

    private static final String REDIRECT_URI = "https://app.example/cb";

    @Mock
    private TenantOAuth2AuthorizationService authorizations;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private OAuth2AuthorizationStateValidator states;

    @Mock
    private AuthenticationProvider delegate;

    private TenantGrantAuthenticationProvider codeProvider;

    private TenantGrantAuthenticationProvider refreshTokenProvider;

    /** 事务的提交、回滚与善后写入，按发生顺序记下：用来断言写入落在行锁事务之内。 */
    private final List<String> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        lenient().doAnswer(invocation -> this.events.add("commit")).when(transactionManager).commit(any());
        lenient().doAnswer(invocation -> this.events.add("rollback")).when(transactionManager).rollback(any());
        AuthorizationRowLock rowLock = new AuthorizationRowLock(authorizations, transactionManager);
        this.codeProvider = TenantGrantAuthenticationProvider.authorizationCode(delegate, rowLock, states);
        this.refreshTokenProvider = TenantGrantAuthenticationProvider.refreshToken(delegate, rowLock, states);
    }

    @Test
    @DisplayName("授权码重放：不进框架，在行锁事务里作废这条授权签出的令牌，提交之后才回 invalid_grant")
    void replayedCodeRevokesIssuedTokens() {
        var replayed = consumedCode();
        when(authorizations.lockByToken(CODE, CODE_TYPE)).thenReturn(replayed);
        doAnswer(invocation -> this.events.add("revokeGrant")).when(authorizations).revokeGrant(replayed);

        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> codeProvider.authenticate(codeRequest()));

        verify(delegate, never()).authenticate(any());
        assertThat(this.events).as("作废令牌的写入与判定同一事务：框架保存是整行回写，锁外再写会把并发刷新的结果覆盖掉")
                .containsExactly("revokeGrant", "commit");
        verify(authorizations, never()).remove(any());
        verifyNoInteractions(states);
    }

    @Test
    @DisplayName("事实不再成立（如用户停用）、链过期、记录没有事实：都回 invalid_grant 并删除授权记录")
    void staleAuthorizationsAreRejectedAndRemoved() {
        var stale = delegation();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(stale);
        when(states.verify(OAuth2TestFixtures.FACTS)).thenReturn("user inactive");
        doAnswer(invocation -> this.events.add("remove")).when(authorizations).remove(stale);
        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> refreshTokenProvider.authenticate(refreshRequest()));
        verify(authorizations).remove(stale);
        assertThat(this.events).as("删除授权记录同样落在行锁事务之内").containsExactly("remove", "commit");
        verify(authorizations, never()).revokeGrant(any());

        var expired = delegation();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(expired);
        when(states.chainExpired(any(), any())).thenReturn(true);
        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> refreshTokenProvider.authenticate(refreshRequest()));
        verify(authorizations).remove(expired);

        var unstamped = withoutFacts();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(unstamped);
        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> refreshTokenProvider.authenticate(refreshRequest()));
        verify(authorizations).remove(unstamped);
        verify(delegate, never()).authenticate(any());
    }

    @Test
    @DisplayName("状态无法判定（租户门禁读不到可信结果）：temporarily_unavailable，不动授权记录")
    void unavailableStateIsTemporarilyUnavailable() {
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(delegation());
        when(states.verify(any())).thenThrow(new TenantGateUnavailableException());

        assertRejected(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE, () -> refreshTokenProvider.authenticate(refreshRequest()));

        verify(authorizations, never()).remove(any());
        verify(authorizations, never()).revokeGrant(any());
        verify(delegate, never()).authenticate(any());
    }

    @Test
    @DisplayName("凭据在授权记录里查不到：交给框架按它自己的规则应答")
    void unknownCredentialIsLeftToTheFramework() {
        var request = refreshRequest();
        var issued = issuedTokens();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(null);
        when(delegate.authenticate(request)).thenReturn(issued);

        assertThat(refreshTokenProvider.authenticate(request)).isSameAs(issued);
        verifyNoInteractions(states);
        verify(authorizations, never()).remove(any());
        verify(authorizations, never()).supersedeAccessToken(any());
    }

    @Test
    @DisplayName("刷新成功：与轮换同一事务里作废被换下的访问令牌；授权码兑换成功不作废任何令牌")
    void refreshSupersedesThePreviousAccessToken() {
        var current = delegation();
        var issued = issuedTokens();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(current);
        when(delegate.authenticate(any())).thenReturn(issued);
        doAnswer(invocation -> this.events.add("supersedeAccessToken")).when(authorizations)
                .supersedeAccessToken(current);

        assertThat(refreshTokenProvider.authenticate(refreshRequest())).isSameAs(issued);
        assertThat(this.events).as("旧访问令牌进黑名单与轮换同一事务").containsExactly("supersedeAccessToken", "commit");
        verify(authorizations, never()).remove(any());

        when(authorizations.lockByToken(CODE, CODE_TYPE)).thenReturn(delegation());
        assertThat(codeProvider.authenticate(codeRequest())).isSameAs(issued);
        verifyNoMoreSupersede();
    }

    @Test
    @DisplayName("两种包装只认各自的授权类型")
    void eachProviderSupportsOnlyItsGrant() {
        assertThat(codeProvider.supports(OAuth2AuthorizationCodeAuthenticationToken.class)).isTrue();
        assertThat(codeProvider.supports(OAuth2RefreshTokenAuthenticationToken.class)).isFalse();
        assertThat(refreshTokenProvider.supports(OAuth2RefreshTokenAuthenticationToken.class)).isTrue();
        assertThat(codeProvider.authenticate(refreshRequest())).as("不是自己的授权类型时返回 null").isNull();
        verifyNoInteractions(authorizations, states, delegate);
    }

    @Test
    @DisplayName("别的客户端拿授权码来兑换：不进框架，作废授权码与它签出的令牌，回 invalid_grant")
    void codeUsedByAnotherClientIsRevoked() {
        var issuedToOwner = delegation();
        when(authorizations.lockByToken(CODE, CODE_TYPE)).thenReturn(issuedToOwner);
        var outsider = new OAuth2AuthorizationCodeAuthenticationToken(CODE, OTHER_CLIENT_PRINCIPAL, REDIRECT_URI, Map.of());

        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> codeProvider.authenticate(outsider));

        verify(delegate, never()).authenticate(any());
        verify(authorizations).revokeGrant(issuedToOwner);
        verify(authorizations, never()).remove(any());
        verifyNoInteractions(states);
    }

    @Test
    @DisplayName("刷新令牌不属于发起请求的客户端：沿用框架的拒绝，不作废这条授权")
    void foreignRefreshTokenIsLeftToTheFramework() {
        var current = delegation();
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(current);
        var outsider = new OAuth2RefreshTokenAuthenticationToken(REFRESH_TOKEN, OTHER_CLIENT_PRINCIPAL, null, Map.of());
        when(delegate.authenticate(outsider))
                .thenThrow(new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT)));

        assertRejected(OAuth2ErrorCodes.INVALID_GRANT, () -> refreshTokenProvider.authenticate(outsider));

        verify(authorizations, never()).revokeGrant(any());
        verify(authorizations, never()).remove(any());
        verify(authorizations, never()).supersedeAccessToken(any());
    }

    @Test
    @DisplayName("存储故障（兑换或刷新本身失败）：temporarily_unavailable，不动授权记录")
    void storageFailureInsideTheExchangeIsTemporarilyUnavailable() {
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(delegation());
        when(delegate.authenticate(any())).thenThrow(new DataAccessResourceFailureException("postgres"));

        assertRejected(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE, () -> refreshTokenProvider.authenticate(refreshRequest()));

        verify(authorizations, never()).remove(any());
        verify(authorizations, never()).revokeGrant(any());
    }

    @Test
    @DisplayName("刷新时旧访问令牌的黑名单写不进：轮换随行锁事务回滚（旧刷新令牌照常可用），回 temporarily_unavailable")
    void blacklistFailureRollsBackTheRotation() {
        when(authorizations.lockByToken(REFRESH_TOKEN, OAuth2TokenType.REFRESH_TOKEN)).thenReturn(delegation());
        when(delegate.authenticate(any())).thenReturn(issuedTokens());
        doAnswer(invocation -> {
            this.events.add("supersedeAccessToken");
            throw new DataAccessResourceFailureException("redis");
        }).when(authorizations).supersedeAccessToken(any());

        assertRejected(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE, () -> refreshTokenProvider.authenticate(refreshRequest()));

        assertThat(this.events).as("提交之后再写黑名单的话，失败时刷新令牌已被消费、旧访问令牌却没作废")
                .containsExactly("supersedeAccessToken", "rollback");
    }

    @Test
    @DisplayName("拒绝后的善后写入失败（如数据库不可用）：temporarily_unavailable，判定与善后整体回滚")
    void settlementFailureIsTemporarilyUnavailable() {
        when(authorizations.lockByToken(CODE, CODE_TYPE)).thenReturn(consumedCode());
        doThrow(new DataAccessResourceFailureException("postgres")).when(authorizations).revokeGrant(any());

        assertRejected(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE,
                () -> codeProvider.authenticate(new OAuth2AuthorizationCodeAuthenticationToken(CODE, CLIENT_PRINCIPAL,
                        REDIRECT_URI, Map.of())));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    private void verifyNoMoreSupersede() {
        verify(authorizations).supersedeAccessToken(any());
    }

    private static OAuth2AuthorizationCodeAuthenticationToken codeRequest() {
        return new OAuth2AuthorizationCodeAuthenticationToken(CODE, CLIENT_PRINCIPAL, REDIRECT_URI, Map.of());
    }

    private static OAuth2RefreshTokenAuthenticationToken refreshRequest() {
        return new OAuth2RefreshTokenAuthenticationToken(REFRESH_TOKEN, CLIENT_PRINCIPAL, null, Map.of());
    }

    private static Authentication issuedTokens() {
        return new OAuth2AccessTokenAuthenticationToken(CLIENT, CLIENT_PRINCIPAL,
                delegation().getAccessToken().getToken());
    }

    private static void assertRejected(String errorCode, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(thrown -> assertThat(((OAuth2AuthenticationException) thrown).getError().getErrorCode())
                        .isEqualTo(errorCode));
    }
}
