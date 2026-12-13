package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.perm.common.security.Ed25519Keys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * 签名增强过滤器
 * <p>
 * 为用户身份请求头签发内部身份凭证（T-ACCESS-180）。Gateway 独占 Ed25519 私钥，下游服务与
 * access-service 只持公钥验签。签名域覆盖
 * {@code tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp}：
 * 凭证只能用于发往同一目标服务的同一方法同一路径，重放或改写任一字段在下游验签失败。
 * </p>
 *
 * <p>请求头：{@link GatewayIdentityCredential#HEADER_SIGNATURE}、
 * {@link GatewayIdentityCredential#HEADER_EXPIRES_AT}、{@link GatewayIdentityCredential#HEADER_KEY_ID}；
 * 身份头由 {@link HeaderEnrichFilter} 注入。私钥或密钥标识未配置、非法时启动失败。
 *
 * <p>过滤器时序以 {@link #getOrder()} 的说明为唯一权威描述。
 * </p>
 */
@Component
public class SignatureEnrichFilter implements GlobalFilter, Ordered {

    private static final String SKIP_AUTH_ATTR = "skipAuth";
    private static final String USER_ID_ATTR = "userId";
    private static final String TENANT_ID_ATTR = "tenantId";
    private static final String SUBJECT_TYPE_CODE_ATTR = "subjectTypeCode";
    private static final String REQUEST_ID_ATTR = "requestId";

    private final GatewayIdentitySigner signer;

    public SignatureEnrichFilter(GatewayProperties gatewayProperties) {
        GatewayProperties.Signature signature = gatewayProperties.getSignature();
        Duration timeToLive = signature.getTimeToLive();
        if (timeToLive == null || timeToLive.compareTo(Duration.ofSeconds(1)) < 0
            || timeToLive.compareTo(Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS)) >= 0) {
            throw new IllegalArgumentException(
                "gateway signature time-to-live must be at least 1s and shorter than "
                    + GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS + "s");
        }
        this.signer = new GatewayIdentitySigner(signature.getActiveKid(),
            Ed25519Keys.parsePrivateKey(signature.getPrivateKey()), timeToLive, Clock.systemUTC());
    }

    /**
     * 执行过滤器逻辑
     * <p>
     * 为非白名单且已认证的请求签发凭证并注入签名请求头。白名单请求、无用户身份的请求不签发
     * （下游不期待身份凭证）。
     * </p>
     *
     * @param exchange 服务器Web交换对象
     * @param chain    过滤器链
     * @return Mono完成信号
     */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 白名单请求跳过签名
        if (Boolean.TRUE.equals(exchange.getAttribute(SKIP_AUTH_ATTR))) {
            return chain.filter(exchange);
        }

        // 泛型 getAttribute 的结果先落到显式类型：保留请求 ID 供上面的装配错误文案使用
        String requestId = exchange.getAttribute(REQUEST_ID_ATTR);

        // 用户身份（由 AuthTokenFilter 设置）：无身份不签发
        Object userId = exchange.getAttribute(USER_ID_ATTR);
        Object tenantId = exchange.getAttribute(TENANT_ID_ATTR);
        if (userId == null || tenantId == null) {
            return chain.filter(exchange);
        }
        Object subjectTypeCode = exchange.getAttribute(SUBJECT_TYPE_CODE_ATTR);
        if (subjectTypeCode == null) {
            // AuthTokenFilter 写用户身份时必写主体类型：缺失属内部错误，不签发语义不明的凭证
            throw new IllegalStateException("authenticated request lacks subjectTypeCode, requestId=" + requestId);
        }
        String targetService = targetService(exchange);

        GatewayIdentitySigner.Issued issued = signer.issue(tenantId.toString(), userId.toString(),
            subjectTypeCode.toString(), targetService, exchange.getRequest().getMethod().name(),
            PathNormalizationFilter.normalizedPath(exchange), clientIp(exchange));

        // set=替换：外部伪造或上游残留的同名头一律被本网关签发的值覆盖
        ServerHttpRequest signedRequest = exchange.getRequest().mutate()
            .headers(headers -> {
                headers.set(GatewayIdentityCredential.HEADER_SIGNATURE, issued.signature());
                headers.set(GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(issued.expiresAt()));
                headers.set(GatewayIdentityCredential.HEADER_KEY_ID, issued.keyId());
            })
            .build();

        return chain.filter(exchange.mutate().request(signedRequest).build());
    }

    /** 目标服务编码取路由元数据 serviceCode，未声明或空白时取路由 ID（取法同 PermissionFilter，空白值另作未声明处理）。 */
    private static String targetService(ServerWebExchange exchange) {
        // GlobalFilter 只在路由命中后执行（未命中由 RoutePredicateHandlerMapping 直接 404），不设「无路由」分支
        Route route = Objects.requireNonNull(exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR),
            "GATEWAY_ROUTE_ATTR is absent: global filters only run for a matched route");
        Object serviceCode = route.getMetadata().get("serviceCode");
        if (serviceCode != null) {
            String value = serviceCode.toString().trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return route.getId();
    }

    /** 网关观测到的直连对端 IP（socket 层 remoteAddr，不读任何请求头）；不可得时为空串占位参与签名。 */
    private static String clientIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        return remote != null && remote.getAddress() != null ? remote.getAddress().getHostAddress() : "";
    }

    /**
     * 获取过滤器执行顺序
     * <p>
     * 返回-35，在 HeaderEnrichFilter(-50) 与 InternalSecretFilter(-40) 之后执行。
     * </p>
     *
     * @return 过滤器顺序值
     */
    @Override
    public int getOrder() {
        return -35;
    }
}
