package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.lang.Nullable;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Function;

/**
 * 授权记录的行锁事务（T-ACCESS-183）：在应用事务里对持有某枚凭据的授权记录加行锁，再执行后续读写。
 * <p>
 * 事务走应用的事务管理器，协议面的 JDBC 挂在 MyBatis 的数据源上——同一事务里框架对授权记录的读写、这里的
 * 加锁语句与领域层的 MyBatis 读取落在同一条连接上，锁一直持有到事务结束。JDBC 与 MyBatis 各拿一条连接是
 * 不行的：行锁护不住后面的读写，并发兑换时每个请求还会同时占两条连接，把连接池占满。
 * </p>
 * <p>
 * 对授权记录的写入都放在 {@link #withLock} 的回调里：锁外没有本类提供的写入口，判定之后另开事务回写会把
 * 并发请求刚提交的结果覆盖掉。
 * </p>
 * <p>
 * 等锁有上限：同一枚授权码或刷新令牌的并发兑换在锁上排队，正常只需毫秒级；等锁超时说明持锁的事务卡住了，
 * 按协议回 {@code temporarily_unavailable}，不让请求无限期挂着。
 * </p>
 */
final class AuthorizationRowLock {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationRowLock.class);

    /** 等锁上限（秒）：协议面 JDBC 的语句超时，也是事务的超时。 */
    static final int WAIT_SECONDS = 10;

    private final TenantOAuth2AuthorizationService authorizations;

    private final TransactionTemplate transaction;

    AuthorizationRowLock(TenantOAuth2AuthorizationService authorizations,
            PlatformTransactionManager transactionManager) {
        this.authorizations = authorizations;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setTimeout(WAIT_SECONDS);
    }

    /**
     * 对持有 {@code tokenValue} 的授权记录加行锁并执行 {@code work}；没有这样的记录时 {@code work} 收到 null。
     * {@code tokenType} 为刷新令牌类型时按刷新令牌值定位，为授权码类型时按授权码值定位，为 null 时不限类型。
     */
    <T> T withLock(String tokenValue, @Nullable OAuth2TokenType tokenType,
            Function<OAuth2Authorization, T> work) {
        try {
            return this.transaction.execute(status -> {
                OAuth2Authorization current = this.authorizations.lockByToken(tokenValue, tokenType);
                return work.apply(current);
            });
        }
        catch (QueryTimeoutException lockWaitTimedOut) {
            log.warn("OAUTH2_ROW_LOCK_TIMEOUT credentialType={} clientIp={}",
                    tokenType == null ? "any" : tokenType.getValue(), AuthFailureLog.clientIp());
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
        }
    }

    /** 行锁保护的对象：{@link #withLock} 的回调里经它读写授权记录与撤销黑名单，写入因此落在同一事务里。 */
    TenantOAuth2AuthorizationService authorizations() {
        return this.authorizations;
    }
}
