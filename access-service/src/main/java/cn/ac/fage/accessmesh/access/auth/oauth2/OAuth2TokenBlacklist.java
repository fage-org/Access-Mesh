package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.infrastructure.OAuth2JwtSupport;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;

/**
 * 访问令牌撤销黑名单（Redis，T-ACCESS-183）。
 * <p>
 * 访问令牌是自包含的 JWT，资源方离线验签看不到授权记录；撤销时把 {@code jti} 写进这里，键随令牌剩余有效期
 * 过期。键前缀与现行手写 OAuth2 的黑名单共用（{@link OAuth2JwtSupport#BLACKLIST_KEY_PREFIX}），资源侧的核对入口
 * 只有一处。只对验签通过的令牌写入：否则任何人都能拿任意字符串制造黑名单键。
 * </p>
 */
public final class OAuth2TokenBlacklist {

    private static final String MARK = "1";

    private final StringRedisTemplate redis;

    public OAuth2TokenBlacklist(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** 撤销一枚访问令牌；剩余有效期不为正时不写（令牌已经自然过期）。 */
    public void revoke(String jti, Instant expiresAt) {
        Duration remaining = Duration.between(Instant.now(), expiresAt);
        if (!remaining.isZero() && !remaining.isNegative()) {
            redis.opsForValue().set(OAuth2JwtSupport.BLACKLIST_KEY_PREFIX + jti, MARK, remaining);
        }
    }

    /** 是否已被撤销。Redis 故障时抛出异常，调用方按无法判定处理，不放行。 */
    public boolean isRevoked(String jti) {
        return MARK.equals(redis.opsForValue().get(OAuth2JwtSupport.BLACKLIST_KEY_PREFIX + jti));
    }
}
