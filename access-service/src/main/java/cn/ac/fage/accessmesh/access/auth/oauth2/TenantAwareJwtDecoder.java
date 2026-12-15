package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;

import java.time.Instant;
import java.util.List;

/**
 * 协议层端点（userinfo）验访问令牌用的解码器（T-ACCESS-183）：在「RS256 验签 + 有效期」之外再核对
 * 令牌属于当前请求路径上的租户，以及租户、用户、客户端的当前状态与撤销黑名单。到期按到期时间本身判定：
 * 验签解码器对 {@code exp} 的时钟偏移容忍不适用于这里，到期即拒绝。
 * <p>
 * 验签通过但 {@code iss} 不是当前租户的 Issuer 时按无效令牌处理——别的租户签发的令牌不能借道本租户路径使用。
 * </p>
 * <p>
 * 对外一律回 {@code invalid_token} 加同一句描述：令牌为什么失效（用户停用、凭据已改、被撤销……）只进日志，
 * 不告诉持有人——持有人未必是令牌的合法主人。
 * </p>
 */
public final class TenantAwareJwtDecoder implements JwtDecoder {

    private static final Logger log = LoggerFactory.getLogger(TenantAwareJwtDecoder.class);

    private static final String ERROR_URI = "https://datatracker.ietf.org/doc/html/rfc6750#section-3.1";

    /** 对外的失效原因：不区分具体情形。 */
    private static final String REJECTED_DESCRIPTION = "The access token is not valid for this request";

    private static final String ISSUER_MISMATCH = "issuer does not belong to the requested tenant";

    private final JwtDecoder signatureDecoder;

    private final OAuth2AuthorizationStateValidator states;

    public TenantAwareJwtDecoder(JwtDecoder signatureDecoder, OAuth2AuthorizationStateValidator states) {
        this.signatureDecoder = signatureDecoder;
        this.states = states;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        Jwt jwt = this.signatureDecoder.decode(token);
        // 验签解码器默认容忍时钟偏移，到期后的令牌在偏移窗口内仍能解码通过；资源方只认到期时间本身
        if (jwt.getExpiresAt() != null && !Instant.now().isBefore(jwt.getExpiresAt())) {
            throw rejected("access token expired", jwt);
        }
        TenantRequestContext tenant = TenantRequestContext.current();
        String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
        // 协议请求之外的解码一律拒绝：没有租户上下文就无从核对状态
        if (tenant == null || !tenant.issuer().equals(issuer)) {
            throw rejected(ISSUER_MISMATCH, jwt);
        }
        String reason = this.states.verifyAccessToken(jwt, tenant);
        if (reason != null) {
            throw rejected(reason, jwt);
        }
        return jwt;
    }

    private static JwtValidationException rejected(String reason, Jwt jwt) {
        log.warn("OAUTH2_ACCESS_TOKEN_REJECTED jti={} reason={} clientIp={}", jwt.getId(),
                AuthFailureLog.safe(reason, AuthFailureLog.REASON_MAX_LEN), AuthFailureLog.clientIp());
        OAuth2Error error = new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, REJECTED_DESCRIPTION, ERROR_URI);
        return new JwtValidationException(REJECTED_DESCRIPTION, List.of(error));
    }
}
