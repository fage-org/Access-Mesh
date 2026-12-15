package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import tools.jackson.databind.json.JsonMapper;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 标准 OAuth2/OIDC 端点由过滤器直接写出的协议错误响应（T-ACCESS-183）。
 * <p>
 * 协议端点不经过 Spring MVC，统一响应体 {@code R<T>} 与它的异常处理器都够不到这里；响应体按 RFC 6749 §5.2
 * 的 {@code {"error", "error_description"}} 写出，且必须带 {@code Cache-Control: no-store}（RFC 6749 §5.1）。
 * </p>
 */
final class OAuth2ProtocolResponses {

    /** 服务暂时无法处理请求（门禁或限流状态无法判定、请求过于频繁）：RFC 6749 没有为这两类情形定义错误码。 */
    static final String UNAVAILABLE_DESCRIPTION = "The authorization server is currently unable to handle the request.";

    static final String RATE_LIMITED_DESCRIPTION = "Too many requests";

    /** 未知或不存在的租户与端点共用同一文案，不区分租户是否开通。 */
    static final String NOT_FOUND_DESCRIPTION = "Unknown tenant or OAuth2 endpoint";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private OAuth2ProtocolResponses() {
    }

    static void notFound(HttpServletResponse response) throws IOException {
        writeError(response, HttpStatus.NOT_FOUND.value(), OAuth2ErrorCodes.INVALID_REQUEST, NOT_FOUND_DESCRIPTION);
    }

    static void unavailable(HttpServletResponse response) throws IOException {
        writeError(response, HttpStatus.SERVICE_UNAVAILABLE.value(), OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE,
                UNAVAILABLE_DESCRIPTION);
    }

    /** 令牌端点被限流拒绝：HTTP 429 + {@code Retry-After}（秒）；不披露阈值与命中的维度。 */
    static void rateLimited(HttpServletResponse response, long retryAfterSeconds) throws IOException {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        writeError(response, HttpStatus.TOO_MANY_REQUESTS.value(), OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE,
                RATE_LIMITED_DESCRIPTION);
    }

    static void writeError(HttpServletResponse response, int status, String error, String description)
            throws IOException {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("error", error);
        if (description != null) {
            body.put("error_description", description);
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.getWriter().write(JSON.writeValueAsString(body));
        response.getWriter().flush();
    }
}
