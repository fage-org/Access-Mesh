package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.model.GatewayResponse;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * 请求路径规范化过滤器（T-ACCESS-180）。
 * <p>
 * 在全部业务过滤器之前对原始请求路径求规范化路径，写入 exchange 属性
 * {@link #NORMALIZED_PATH_ATTRIBUTE}；白名单、透传、签名域与后续路由匹配都只消费这一份结果，
 * 不各自读原始路径——各读各的会出现「按 A 路径放行、按 B 路径签名」的分裂。
 * 含 {@code ..} 穿越段或转义非法的路径直接回 HTTP 400，不进入后续过滤器。
 * </p>
 * <p>
 * 过滤器时序以 {@link #getOrder()} 的说明为唯一权威描述：先于 {@code BrowserSessionFilter}(-85)、
 * {@code WhitelistFilter}(-80) 与 {@code OAuth2PassthroughFilter}(-79)，晚于请求 ID 生成(-100)
 * 与请求头清洗(-90)，使拒绝响应能带上请求 ID。
 * </p>
 */
@Component
public class PathNormalizationFilter implements GlobalFilter, Ordered {

    /** exchange 属性键：本请求的规范化路径。 */
    public static final String NORMALIZED_PATH_ATTRIBUTE = "normalizedPath";

    private static final String REQUEST_ID_ATTR = "requestId";
    private static final Logger log = LoggerFactory.getLogger(PathNormalizationFilter.class);

    private final ObjectMapper objectMapper;

    public PathNormalizationFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        try {
            normalizedPath(exchange);
        } catch (IllegalArgumentException e) {
            return rejectInvalidPath(exchange);
        }
        return chain.filter(exchange);
    }

    /**
     * 取本请求的规范化路径。
     * <p>
     * 本过滤器执行后属性必然存在；属性缺失（过滤器尚未执行）时按原始请求路径现算并写入。
     * 非法路径抛 {@link IllegalArgumentException}——HTTP 400 的唯一拦截点是本过滤器，
     * 其他调用方遇到该异常即验签或匹配失败。
     * </p>
     */
    public static String normalizedPath(ServerWebExchange exchange) {
        String normalized = exchange.getAttribute(NORMALIZED_PATH_ATTRIBUTE);
        if (normalized == null) {
            normalized = RequestPathUtil.normalizedPath(exchange.getRequest().getURI().getRawPath());
            exchange.getAttributes().put(NORMALIZED_PATH_ATTRIBUTE, normalized);
        }
        return normalized;
    }

    private Mono<Void> rejectInvalidPath(ServerWebExchange exchange) {
        // 原始路径由请求方控制，不进日志：只记请求 ID 与固定原因
        // 泛型 getAttribute 的结果先落到显式类型：直接传给 String.valueOf / log 重载会被推断成别的重载
        String requestId = exchange.getAttribute(REQUEST_ID_ATTR);
        log.warn("GATEWAY_REJECT requestId={}, reason=invalid-request-path", requestId);
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.BAD_REQUEST);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        GatewayResponse body = GatewayResponse.error(HttpStatus.BAD_REQUEST.value(), "请求路径非法");
        if (requestId != null) {
            body.setRequestId(requestId);
            body.setTraceId(requestId);
        }
        try {
            DataBuffer buffer = response.bufferFactory().wrap(objectMapper.writeValueAsBytes(body));
            return response.writeWith(Mono.just(buffer));
        } catch (JacksonException e) {
            return response.setComplete();
        }
    }

    /**
     * 获取过滤器执行顺序
     * <p>
     * 返回 -88：在请求头清理(-90)之后、会话与认证相关过滤器({@code BrowserSessionFilter} -85、
     * {@code WhitelistFilter} -80、{@code OAuth2PassthroughFilter} -79)之前执行。
     * </p>
     *
     * @return 过滤器顺序值
     */
    @Override
    public int getOrder() {
        return -88;
    }
}
