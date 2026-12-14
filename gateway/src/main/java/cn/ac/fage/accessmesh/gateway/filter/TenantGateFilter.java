package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.ac.fage.accessmesh.gateway.model.GatewayResponse;
import cn.ac.fage.accessmesh.gateway.service.TenantGateResolver;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** 在权限快照查询之前读取共享生命周期门禁，不缓存可放行结果。 */
@Component
public class TenantGateFilter implements GlobalFilter, Ordered {
    private final ReactiveStringRedisTemplate redis;
    private final TenantGateResolver resolver;
    private final ObjectMapper json;

    public TenantGateFilter(ReactiveStringRedisTemplate redis, TenantGateResolver resolver, ObjectMapper json) {
        this.redis = redis;
        this.resolver = resolver;
        this.json = json;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (Boolean.TRUE.equals(exchange.getAttribute("skipAuth"))) return chain.filter(exchange);
        Object tenant = exchange.getAttribute("tenantId");
        Object currentVersion = exchange.getAttribute(AuthTokenFilter.CREDENTIAL_VERSION_ATTR);
        TenantSessionStamp stamp = exchange.getAttribute(AuthTokenFilter.STAMP_ATTR);
        long tenantId;
        long currentCredentialVersion;
        try {
            tenantId = Long.parseLong(String.valueOf(tenant));
            currentCredentialVersion = Long.parseLong(String.valueOf(currentVersion));
            if (tenantId <= 0 || stamp == null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException exception) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, 401, "登录已过期，请重新登录");
        }
        return gate(tenantId).flatMap(state -> {
            if (state.status() == TenantGateState.Status.UNAVAILABLE)
                return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, 11113, "租户门禁暂不可用");
            if (state.status() == TenantGateState.Status.DISABLED)
                return reject(exchange, HttpStatus.FORBIDDEN, 11112, "租户已停用");
            // 租户代次或凭据代次落后（停用后恢复、改密或密码重置之后签发的旧令牌）均按会话失效
            if (!stamp.admits(state, currentCredentialVersion))
                return reject(exchange, HttpStatus.UNAUTHORIZED, 401, "登录已过期，请重新登录");
            // 强制改密期的放行清单按共享规范化路径匹配（T-ACCESS-181）：下游按同一规范化路径把请求
            // 路由到自助入口，带矩阵参数或尾斜杠的写法不会被挡在改密之外
            if (stamp.forceResetPwd() && !TenantSessionStamp.allowsForcedReset(
                PathNormalizationFilter.normalizedPath(exchange)))
                return reject(exchange, HttpStatus.FORBIDDEN, 10012, "请先修改初始密码");
            return chain.filter(exchange);
        }).onErrorResume(GateUnavailableException.class,
            exception -> reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, 11113, "租户门禁暂不可用"));
    }

    /**
     * 共享门禁的当前事实：正常流量是普通单键 GET；键缺失、格式非法、类型不符（WRONGTYPE）或处于预阻断时
     * 经 access-service 回源（同一租户并发请求合并）。真正的 Redis 读取失败不回源，直接 fail-closed。
     */
    private Mono<TenantGateState> gate(long tenantId) {
        return Mono.defer(() -> redis.opsForValue().get(TenantGateProtocol.key(tenantId)))
            .map(TenantGateState::fromWire)
            .defaultIfEmpty(TenantGateState.unavailable())
            .onErrorResume(TenantGateProtocol::isWrongType, ignored -> Mono.just(TenantGateState.unavailable()))
            .onErrorMap(exception -> new GateUnavailableException(exception))
            .flatMap(state -> state.needsResolve()
                ? resolver.resolve(tenantId)
                    // 回源必须给出可用事实：空结果同样是未知状态
                    .switchIfEmpty(Mono.error(new IllegalStateException("tenant gate resolve returned no state")))
                    .onErrorMap(exception -> new GateUnavailableException(exception))
                : Mono.just(state));
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, int code, String message) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        var body = GatewayResponse.error(code, message);
        Object requestId = exchange.getAttribute("requestId");
        if (requestId != null) {
            body.setRequestId(requestId.toString());
            body.setTraceId(requestId.toString());
        }
        try {
            return response.writeWith(Mono.just(response.bufferFactory().wrap(json.writeValueAsBytes(body))));
        } catch (JacksonException exception) {
            return Mono.error(exception);
        }
    }

    @Override
    public int getOrder() { return -65; }

    /** 门禁读取与回源失败：仅包住 Redis 与回源链路，下游过滤器的异常不转换。 */
    static final class GateUnavailableException extends RuntimeException {
        GateUnavailableException(Throwable cause) { super(cause); }
    }
}
