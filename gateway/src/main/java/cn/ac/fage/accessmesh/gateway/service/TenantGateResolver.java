package cn.ac.fage.accessmesh.gateway.service;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.common.security.TenantGateProtocol;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveReq;
import cn.ac.fage.accessmesh.common.security.TenantGateResolveResp;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 租户门禁回源客户端（T-ACCESS-167）。
 * <p>
 * Gateway 不直连数据库：Redis 门禁键缺失、格式非法或处于预阻断时，经 access-service 内部端点
 * （内部服务认证）读取数据库已提交事实，由 access-service 同步回填 Redis。同一租户的并发回源在
 * 进程内合并为一次调用；调用结束即移除，不缓存结果——可放行状态只存在于共享 Redis。
 * 任何失败（不可达、超时、非成功信封）向上传播，由门禁过滤器 fail-closed。
 * </p>
 */
@Service
public class TenantGateResolver {
    private static final Logger log = LoggerFactory.getLogger(TenantGateResolver.class);
    /** 回源总时限上限：与权限快照回源截止同量级，超过即失去「短超时」意义。 */
    static final Duration MAX_TIMEOUT = Duration.ofSeconds(5);

    private final WebClient webClient;
    private final Duration timeout;
    private final ConcurrentHashMap<Long, Mono<TenantGateState>> inFlight = new ConcurrentHashMap<>();

    @Value("${perm.internal-secret:}")
    private String internalSecret;

    @Autowired
    public TenantGateResolver(WebClient.Builder loadBalancedWebClientBuilder, GatewayProperties gatewayProperties) {
        GatewayProperties.Permission permission = gatewayProperties.getPermission();
        String baseUrl = permission.getServiceUrl().replace("lb://", "");
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            baseUrl = "http://" + baseUrl;
        }
        this.webClient = loadBalancedWebClientBuilder.baseUrl(baseUrl).build();
        this.timeout = permission.getTenantGateResolveTimeout();
    }

    /** 供单测直接装配。 */
    TenantGateResolver(WebClient webClient, Duration timeout, String internalSecret) {
        this.webClient = webClient;
        this.timeout = timeout;
        this.internalSecret = internalSecret;
    }

    @PostConstruct
    void validate() {
        if (timeout == null || timeout.isZero() || timeout.isNegative() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalStateException(
                "gateway.permission.tenant-gate-resolve-timeout 必须在 0 到 5 秒之间，当前值: " + timeout);
        }
    }

    /** 同一租户的并发回源共享同一次调用与同一个时限。 */
    public Mono<TenantGateState> resolve(long tenantId) {
        return inFlight.computeIfAbsent(tenantId, this::shared);
    }

    private Mono<TenantGateState> shared(long tenantId) {
        AtomicReference<Mono<TenantGateState>> reference = new AtomicReference<>();
        Mono<TenantGateState> shared = Mono.defer(() -> call(tenantId))
            .doOnTerminate(() -> remove(tenantId, reference.get()))
            .doOnCancel(() -> remove(tenantId, reference.get()))
            .cache();
        reference.set(shared);
        return shared;
    }

    private Mono<TenantGateState> call(long tenantId) {
        return webClient.post()
            .uri(TenantGateProtocol.RESOLVE_PATH)
            .header("X-Internal-Secret", internalSecret)
            .contentType(MediaType.APPLICATION_JSON)
            .bodyValue(new TenantGateResolveReq(tenantId))
            .retrieve()
            .bodyToMono(new ParameterizedTypeReference<R<TenantGateResolveResp>>() {})
            .timeout(timeout)
            .map(response -> decode(tenantId, response))
            .doOnError(exception -> log.warn("Tenant gate resolve failed tenantId={} reason={}",
                tenantId, exception.getClass().getSimpleName()));
    }

    private static TenantGateState decode(long tenantId, R<TenantGateResolveResp> response) {
        TenantGateState state = response == null || response.getCode() != 200 || response.getData() == null
            ? TenantGateState.unavailable() : response.getData().state();
        if (state.needsResolve()) {
            throw new IllegalStateException("tenant gate resolve rejected for tenant " + tenantId);
        }
        return state;
    }

    private void remove(long tenantId, Mono<TenantGateState> mono) {
        if (mono != null) {
            inFlight.remove(tenantId, mono);
        }
    }
}
