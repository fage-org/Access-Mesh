package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 过期授权记录的清理（T-ACCESS-183）：每小时删除 {@code oauth2_authorization} 里已经没有任何有效凭据的行。
 * <p>
 * 一条记录在其全部凭据过期之后就没有用处：访问令牌靠 JWT 自身的有效期，刷新令牌的链一旦过期必须重新授权。
 * 没有清理的话这张表只增不减——等待用户同意的授权请求每来一次就落一行，用户不提交就永远留在表里。
 * </p>
 * <p>
 * 只有「创建满一小时，且每种凭据都未签发或已过期满一小时」的行才删除。留一小时余量是为了不碰进行中的
 * 流程（授权码刚签发、令牌刚轮换的记录）。时间取数据库时钟，多实例各自执行，删到同一行时后者删不到任何东西。
 * </p>
 */
@Component
public class OAuth2AuthorizationCleanup {

    private static final Logger log = LoggerFactory.getLogger(OAuth2AuthorizationCleanup.class);

    /**
     * 凭据列的过期时间：授权码、访问令牌、ID 令牌、刷新令牌、用户码、设备码。{@code *_expires_at} 全为空的行
     * 只有等待同意的授权请求，按创建时间判断。
     */
    private static final String DELETE_EXPIRED_SQL = """
            DELETE FROM oauth2_authorization
             WHERE created_at < now() - INTERVAL '1 hour'
               AND (authorization_code_expires_at IS NULL OR authorization_code_expires_at < now() - INTERVAL '1 hour')
               AND (access_token_expires_at IS NULL OR access_token_expires_at < now() - INTERVAL '1 hour')
               AND (oidc_id_token_expires_at IS NULL OR oidc_id_token_expires_at < now() - INTERVAL '1 hour')
               AND (refresh_token_expires_at IS NULL OR refresh_token_expires_at < now() - INTERVAL '1 hour')
               AND (user_code_expires_at IS NULL OR user_code_expires_at < now() - INTERVAL '1 hour')
               AND (device_code_expires_at IS NULL OR device_code_expires_at < now() - INTERVAL '1 hour')
            """;

    private final JdbcOperations jdbcOperations;

    public OAuth2AuthorizationCleanup(JdbcOperations jdbcOperations) {
        this.jdbcOperations = jdbcOperations;
    }

    /** @return 删除的行数 */
    public int deleteExpired() {
        int deleted = this.jdbcOperations.update(DELETE_EXPIRED_SQL);
        if (deleted > 0) {
            log.info("OAUTH2_AUTHORIZATION_CLEANED deleted={}", deleted);
        }
        return deleted;
    }

    @Scheduled(initialDelayString = "PT10M", fixedDelayString = "PT1H")
    void scheduled() {
        deleteExpired();
    }
}
