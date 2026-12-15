package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2RefreshTokenAuthenticationToken;

import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 授权码兑换与刷新令牌两种授权的外层包装（T-ACCESS-183）：在框架的认证提供器外面加行锁事务与状态核对。
 * <p>
 * 执行顺序：开启事务 → 对持有这枚授权码/刷新令牌的授权记录加行锁 → 核对授权事实与当前状态 → 执行框架的
 * 兑换/刷新逻辑并在同一事务里提交。两个请求并发使用同一枚凭据时，后到的在行锁上等到先到的提交，再读到的
 * 已是消费后的状态，被按已使用拒绝——授权码与刷新令牌因此只能被消费一次。
 * </p>
 * <p>
 * 状态核对：授权记录没有事实、委托链已过绝对期限、租户停用或会话代次变化、用户停用或凭据代次变化，
 * 都在框架消费之前拒绝，并在同一事务里删除这条授权记录——链已经失效，不留着等状态恢复后复活。
 * </p>
 * <p>
 * 重放：已经消费过的授权码再次出现，按 RFC 6749 §4.1.2 作废它签出的访问令牌与刷新令牌后拒绝。
 * 别的客户端拿授权码来兑换同样在进框架之前判定：作废授权码与它签出的令牌并拒绝——授权码已经泄露。刷新令牌不属于
 * 发起请求的客户端时沿用框架的拒绝、不作废：换一个客户端身份本来就用不了它，作废只会让一次误用迫使用户重新授权。
 * </p>
 * <p>
 * 对授权记录的每一笔写入都落在行锁事务之内：框架保存授权记录是整行回写，判定之后再开事务去写，会把两次事务之间
 * 并发刷新刚提交的结果覆盖回旧值。刷新轮换后被换下的访问令牌也在同一事务里进撤销黑名单——提交之后再写的话，
 * 两步之间失败会留下已经消费的刷新令牌和没有作废的旧访问令牌。拒绝本身是运行时异常，所以善后写入先提交、再抛。
 * </p>
 * <p>
 * 状态读不到可信结果（租户门禁、撤销黑名单或数据库不可用）一律回 {@code temporarily_unavailable}，
 * 不让基础设施故障变成没有协议语义的服务器错误。
 * </p>
 */
final class TenantGrantAuthenticationProvider implements AuthenticationProvider {

    private static final Logger log = LoggerFactory.getLogger(TenantGrantAuthenticationProvider.class);

    private final Class<? extends Authentication> type;

    private final String grantName;

    private final OAuth2TokenType credentialType;

    private final AuthenticationProvider delegate;

    private final AuthorizationRowLock rowLock;

    private final OAuth2AuthorizationStateValidator states;

    private final Clock clock;

    private TenantGrantAuthenticationProvider(Class<? extends Authentication> type, String grantName,
                                              OAuth2TokenType credentialType, AuthenticationProvider delegate,
                                              AuthorizationRowLock rowLock, OAuth2AuthorizationStateValidator states,
                                              Clock clock) {
        this.type = type;
        this.grantName = grantName;
        this.credentialType = credentialType;
        this.delegate = delegate;
        this.rowLock = rowLock;
        this.states = states;
        this.clock = clock;
    }

    static TenantGrantAuthenticationProvider authorizationCode(AuthenticationProvider delegate,
            AuthorizationRowLock rowLock, OAuth2AuthorizationStateValidator states) {
        return new TenantGrantAuthenticationProvider(OAuth2AuthorizationCodeAuthenticationToken.class,
                "authorization_code", new OAuth2TokenType("code"), delegate, rowLock, states, Clock.systemUTC());
    }

    static TenantGrantAuthenticationProvider refreshToken(AuthenticationProvider delegate,
            AuthorizationRowLock rowLock, OAuth2AuthorizationStateValidator states) {
        return new TenantGrantAuthenticationProvider(OAuth2RefreshTokenAuthenticationToken.class,
                "refresh_token", OAuth2TokenType.REFRESH_TOKEN, delegate, rowLock, states, Clock.systemUTC());
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        String credential = credentialOf(authentication);
        if (credential == null) {
            return null;
        }
        AtomicReference<Rejection> rejection = new AtomicReference<>();
        Rejection rejected;
        try {
            Authentication result = this.rowLock.withLock(credential, this.credentialType, current -> {
                TenantOAuth2AuthorizationService authorizations = this.rowLock.authorizations();
                if (current != null) {
                    Rejection refused = rejectionOf(authentication, current);
                    if (refused != null) {
                        // 善后写入提交之后才抛出拒绝：拒绝是运行时异常，在事务里抛会把这些写入一并回滚
                        refused.settle(authorizations);
                        rejection.set(refused);
                        return null;
                    }
                    if (OAuth2TokenType.REFRESH_TOKEN.equals(this.credentialType)) {
                        // 刷新成功之后作废被换下的访问令牌；轮换失败则不作废
                        Authentication rotated = this.delegate.authenticate(authentication);
                        authorizations.supersedeAccessToken(current);
                        return rotated;
                    }
                }
                return this.delegate.authenticate(authentication);
            });
            rejected = rejection.get();
            if (rejected == null) {
                return result;
            }
        }
        catch (TenantGateUnavailableException | OAuth2StateUnavailableException | DataAccessException unavailable) {
            log.warn("OAUTH2_STATE_UNAVAILABLE endpoint=token grant={} reason={} clientIp={}", this.grantName,
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            throw rejected(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE);
        }
        recordFailure(rejected.authorization(), rejected.reason());
        throw rejected(OAuth2ErrorCodes.INVALID_GRANT);
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return this.type.isAssignableFrom(authentication);
    }

    private String credentialOf(Authentication authentication) {
        if (!this.type.isInstance(authentication)) {
            return null;
        }
        return OAuth2TokenType.REFRESH_TOKEN.equals(this.credentialType)
                ? ((OAuth2RefreshTokenAuthenticationToken) authentication).getRefreshToken()
                : ((OAuth2AuthorizationCodeAuthenticationToken) authentication).getCode();
    }

    /** 凭据已被消费、不属于发起请求的客户端或事实不再成立时返回拒绝方式；仍然成立返回 null。 */
    private Rejection rejectionOf(Authentication authentication, OAuth2Authorization authorization) {
        if (OAuth2TokenType.REFRESH_TOKEN.equals(this.credentialType)) {
            String reason = staleReason(authorization);
            return reason == null ? null : Rejection.stale(authorization, reason);
        }
        OAuth2AuthorizationCodeAuthenticationToken codeRequest = (OAuth2AuthorizationCodeAuthenticationToken) authentication;
        if (usedByAnotherClient((Authentication) codeRequest.getPrincipal(), authorization)) {
            return Rejection.foreign(authorization);
        }
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        if (code != null && code.isInvalidated()) {
            return Rejection.replay(authorization);
        }
        String reason = staleReason(authorization);
        return reason == null ? null : Rejection.stale(authorization, reason);
    }

    /**
     * 发起兑换的不是签发这枚授权码的客户端。框架同样拒绝，但它随拒绝写入的「授权码作废」会被事务回滚抵消；
     * 这里提前判定，让作废落在善后事务里，并留下失败日志。
     */
    private static boolean usedByAnotherClient(Authentication clientPrincipal, OAuth2Authorization authorization) {
        return clientPrincipal instanceof OAuth2ClientAuthenticationToken client && client.isAuthenticated()
                && !authorization.getRegisteredClientId().equals(client.getRegisteredClient().getId());
    }

    /** 事实不再成立时返回原因；仍成立返回 null。 */
    private String staleReason(OAuth2Authorization authorization) {
        AuthorizationFacts facts = AuthorizationFacts.from(authorization);
        if (facts == null) {
            return "authorization without tenant facts";
        }
        if (this.states.chainExpired(facts, this.clock.instant())) {
            return "delegation chain expired";
        }
        return this.states.verify(facts);
    }

    private static void recordFailure(OAuth2Authorization authorization, String reason) {
        log.warn("OAUTH2_FAILED registeredClientId={} reason={} clientIp={} userAgent={}",
                AuthFailureLog.safe(authorization.getRegisteredClientId(), AuthFailureLog.IDENTIFIER_MAX_LEN),
                AuthFailureLog.safe(reason, AuthFailureLog.REASON_MAX_LEN),
                AuthFailureLog.clientIp(), AuthFailureLog.userAgent());
    }

    private static OAuth2AuthenticationException rejected(String errorCode) {
        return new OAuth2AuthenticationException(new OAuth2Error(errorCode));
    }

    /** 拒绝一枚凭据时对授权记录的处置。 */
    private record Rejection(OAuth2Authorization authorization, String reason, boolean revokeIssued) {

        static Rejection replay(OAuth2Authorization authorization) {
            return new Rejection(authorization, "authorization code replayed", true);
        }

        /** 别的客户端拿来兑换：授权码已经泄露，连同它签出的令牌一起作废。 */
        static Rejection foreign(OAuth2Authorization authorization) {
            return new Rejection(authorization, "authorization code used by another client", true);
        }

        static Rejection stale(OAuth2Authorization authorization, String reason) {
            return new Rejection(authorization, reason, false);
        }

        /** 重放或被别的客户端使用：作废这条授权签出的令牌；事实失效：删除授权记录。 */
        void settle(TenantOAuth2AuthorizationService authorizations) {
            if (revokeIssued) {
                authorizations.revokeGrant(authorization);
            }
            else {
                authorizations.remove(authorization);
            }
        }
    }
}
