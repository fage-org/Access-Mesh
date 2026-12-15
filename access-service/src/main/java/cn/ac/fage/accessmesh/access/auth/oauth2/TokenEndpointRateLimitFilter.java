package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitUnavailableException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimitedException;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.infrastructure.util.HttpRequestUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 令牌端点的防爆破限流（T-ACCESS-183，接入 T-ACCESS-182 的限流器）。
 * <p>
 * 令牌端点在过滤器链里处理，{@code AuthRateLimitExceptionHandler} 拦不到限流异常，所以在这里直接写出响应：
 * 超限是 HTTP 429 + {@code Retry-After}，无法判定是 HTTP 503，响应体按协议错误 JSON。判定先于客户端认证，
 * 被拒请求不执行客户端密钥比对。
 * </p>
 * <p>
 * 主体标识是 {@code {tenantCode}:{clientId}}。客户端标识取 Basic 认证头里的用户名（按客户端认证的同一规则解码），
 * 没有则取 {@code client_id} 表单参数；两者都没有（畸形请求）时归入该租户的空客户端桶，超过列宽的取值归入
 * 一个固定的超长桶，同样受主体与 IP 两个维度的限制。
 * </p>
 */
public final class TokenEndpointRateLimitFilter extends OncePerRequestFilter {

    private static final RequestMatcher TOKEN_ENDPOINT =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/oauth2/*/token");

    private final AuthRateLimiter rateLimiter;

    public TokenEndpointRateLimitFilter(AuthRateLimiter rateLimiter) {
        this.rateLimiter = rateLimiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (TOKEN_ENDPOINT.matches(request)) {
            TenantRequestContext tenant = TenantRequestContext.require();
            try {
                rateLimiter.check(AuthRateLimiter.Scene.OAUTH2_TOKEN, HttpRequestUtils.getClientIp(request),
                        tenant.tenantCode() + ":" + clientId(request));
            }
            catch (AuthRateLimitedException limited) {
                OAuth2ProtocolResponses.rateLimited(response, limited.retryAfterSeconds());
                return;
            }
            catch (AuthRateLimitUnavailableException unavailable) {
                OAuth2ProtocolResponses.unavailable(response);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** 客户端标识的列宽（{@code sys_oauth2_client.client_id}）：更长的取值不可能对应任何客户端。 */
    static final int CLIENT_ID_MAX_LENGTH = 128;

    /**
     * 超过列宽的客户端标识归入的固定标识：长度同样超过列宽，不会与任何真实客户端落进同一个主体桶。
     */
    static final String OVERSIZED_CLIENT_ID = "#".repeat(CLIENT_ID_MAX_LENGTH + 1);

    static String clientId(HttpServletRequest request) {
        String clientId = basicUsername(request.getHeader("Authorization"));
        if (clientId == null) {
            String parameter = request.getParameter("client_id");
            clientId = parameter == null ? "" : parameter;
        }
        // 令牌端点没有 DTO 校验：不加限制的话任意长的 client_id 会原样进 Redis 键与告警去重键
        return clientId.length() > CLIENT_ID_MAX_LENGTH ? OVERSIZED_CLIENT_ID : clientId;
    }

    /**
     * Basic 认证头里的客户端标识；不是 Basic 头或解不出来时返回 null。解码与客户端认证一致：先 Base64，再按表单
     * 编码解码（RFC 6749 §2.3.1，{@code client_id} 与密钥先做表单编码再拼成 Basic 凭据）——不解码的话，
     * 同一个客户端换个百分号写法就落进另一个主体桶。
     */
    static String basicUsername(String authorization) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            return null;
        }
        try {
            String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()),
                    StandardCharsets.UTF_8);
            int separator = decoded.indexOf(':');
            return URLDecoder.decode(separator < 0 ? decoded : decoded.substring(0, separator), StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
