package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.common.cache.CacheCatalogEntry;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import cn.ac.fage.accessmesh.gateway.cache.GatewayCacheCatalog;
import cn.ac.fage.accessmesh.gateway.cache.InvalidationMarker;
import cn.ac.fage.accessmesh.gateway.cache.InvalidationMarker.LoadToken;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheInvalidator;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotLoadRegistry;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.model.GatewayResponse;
import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher;
import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher.Decision;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;

/**
 * 操作准入过滤器（T-ACCESS-059 / T-ACCESS-181）。
 * <p>
 * 两层缓存（T-ACCESS-181，取代按用户合装「服务全部路由 + 用户候选」的单份快照）：
 * <ul>
 *   <li>服务路由表 {@code (tenantId, serviceCode)} → {@link AdmissionRoutesSnapshot}（带预编译路由表，
 *       catalog {@code gw:interface-admission-routes}），与主体无关、同服务所有用户共享一份；</li>
 *   <li>用户准入候选 {@code (tenantId, subjectTypeCode, userId, serviceCode)} →
 *       {@link InterfaceAdmissionCandidatesResp}（catalog {@code gw:interface-admission-candidates}）。</li>
 * </ul>
 * 两层都经统一 {@link CacheService}（L1_ONLY，TTL≤15s）。判定流程：
 * <ol>
 *   <li>两层各自读缓存：缺失、被显式失效标记或已过期的层回源拉取并缓存，另一层照常复用</li>
 *   <li>本地判定（{@link InterfaceAdmissionMatcher}，固定判定序）返回四态：
 *     <ul>
 *       <li>{@link Decision#ALLOW} → MAY_ENTER 放行（无条件分支，或可下发条件在网关本地求值通过；
 *           业务层做最终实例检查）</li>
 *       <li>{@link Decision#FALLBACK} → 同步调 interface-admission 在线判定（仅传 clientIp）</li>
 *       <li>{@link Decision#DENY} → 403 拒绝（正常准入拒绝，拒绝证据记网关本地 WARN 日志）</li>
 *       <li>{@link Decision#CONFIG_FAULT} → 503 配置故障（路由歧义/未知 schema/时效失败，
 *           不伪装用户无权限）</li>
 *     </ul>
 *   </li>
 * </ol>
 * </p>
 * <p>
 * 安全边界（沿 T-ACCESS-008，回退=回滚网关版本）：
 * <ul>
 *   <li><b>固定 fail-closed</b>：任一层回源不可达、显式失效后回源失败、服务端配置故障信封
 *       （20070/20071 等 data=null）、未知异常一律 503，不 stale-allow</li>
 *   <li><b>5 秒全链路硬截止</b>：两层加载（并行）与失效竞争重试共享同一墙钟截止，重试不重新计时，
 *       超截止不写缓存固定 503</li>
 *   <li>保留失效代际校验（{@link InvalidationMarker}，按租户分片）、逐层逐键回源去重
 *       （{@link InterfaceSnapshotLoadRegistry}）与订阅重连全量清空</li>
 *   <li>全部路径判定只读共享规范化路径：准入路由匹配、authenticated-only 清单与在线回源传入的路径
 *       是同一份，与 access-service 在线判定结论一致</li>
 * </ul>
 * 执行顺序：-60
 * </p>
 */
@Component
public class PermissionFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(PermissionFilter.class);
    /** 仅用于 authenticated-only 清单的配置式模式匹配（准入路由匹配走共享路由表，不在这里）。 */
    private static final AntPathMatcher AUTHENTICATED_ONLY_MATCHER = new AntPathMatcher();
    private static final String SKIP_AUTH_ATTR = "skipAuth";
    private static final String USER_ID_ATTR = "userId";
    private static final String TENANT_ID_ATTR = "tenantId";
    private static final String SUBJECT_TYPE_CODE_ATTR = "subjectTypeCode";

    private final PermissionClient permissionClient;
    private final InterfaceAdmissionMatcher admissionMatcher;
    private final CacheService cacheService;
    private final InvalidationMarker invalidationMarker;
    private final InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry;
    private final InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry;
    private final InterfaceSnapshotCacheInvalidator invalidator;
    private final ObjectMapper objectMapper;
    private final Duration snapshotLoadDeadline;
    private final List<String> authenticatedOnlyPaths;

    // 监控指标（固定 fail-closed；来源 tag 区分快照/在线回源）
    private final Counter unreachableSnapshotCounter;
    private final Counter unreachableAdmissionCounter;
    private final Counter fallbackClosedDeniedCounter;
    private final Counter deadlineExceededCounter;
    // 本地判定四态分布：可下发条件在网关本地求值（T-ACCESS-176）后 ALLOW / DENY 不再必然经过在线回源，
    // 按 decision 标签可以看出本地判定与回源的占比
    private final Map<Decision, Counter> localDecisionCounters;

    /**
     * 构造函数注入依赖
     *
     * @param permissionClient   权限校验客户端（interface-admission 族）
     * @param admissionMatcher   准入本地匹配器（两层快照 + 共享 CEL 条件求值）
     * @param cacheService       统一缓存服务（L1_ONLY，两层 gw:interface-admission-* 目录）
     * @param invalidationMarker 失效代际标记
     * @param routesRegistry     路由表层回源去重登记
     * @param candidatesRegistry 候选层回源去重登记
     * @param invalidator        快照失效器（回填成功后 track 登记跟踪索引）
     * @param gatewayProperties  网关配置属性
     * @param objectMapper       JSON序列化工具
     * @param meterRegistry      Micrometer 指标注册表
     */
    public PermissionFilter(PermissionClient permissionClient,
                            InterfaceAdmissionMatcher admissionMatcher,
                            CacheService cacheService,
                            InvalidationMarker invalidationMarker,
                            InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry,
                            InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry,
                            InterfaceSnapshotCacheInvalidator invalidator,
                            GatewayProperties gatewayProperties,
                            ObjectMapper objectMapper,
                            MeterRegistry meterRegistry) {
        this.permissionClient = permissionClient;
        this.admissionMatcher = admissionMatcher;
        this.cacheService = cacheService;
        this.invalidationMarker = invalidationMarker;
        this.routesRegistry = routesRegistry;
        this.candidatesRegistry = candidatesRegistry;
        this.invalidator = invalidator;
        this.objectMapper = objectMapper;
        this.snapshotLoadDeadline = gatewayProperties.getPermission().getSnapshotLoadDeadline();
        List<String> configuredAuthOnly = gatewayProperties.getPermission().getAuthenticatedOnlyPaths();
        this.authenticatedOnlyPaths = configuredAuthOnly == null ? List.of() : List.copyOf(configuredAuthOnly);

        this.unreachableSnapshotCounter = Counter.builder("gateway.perm.unreachable")
            .tag("source", "snapshot")
            .description("Access-service unreachable during admission snapshot fetch")
            .register(meterRegistry);
        this.unreachableAdmissionCounter = Counter.builder("gateway.perm.unreachable")
            .tag("source", "interface_admission")
            .description("Access-service unreachable during online admission fallback")
            .register(meterRegistry);
        this.fallbackClosedDeniedCounter = Counter.builder("gateway.perm.fallback")
            .tag("mode", "closed").tag("reason", "denied")
            .description("Fail-closed: request denied when access-service unreachable")
            .register(meterRegistry);
        this.deadlineExceededCounter = Counter.builder("gateway.perm.fallback")
            .tag("mode", "closed").tag("reason", "deadline_exceeded")
            .description("Fail-closed: snapshot load exceeded the full-chain wall-clock deadline")
            .register(meterRegistry);
        this.localDecisionCounters = new EnumMap<>(Decision.class);
        for (Decision decision : Decision.values()) {
            localDecisionCounters.put(decision, Counter.builder("gateway.perm.local-decision")
                .tag("decision", decision.name())
                .description("Admission decisions made by the gateway from the local snapshot")
                .register(meterRegistry));
        }
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Boolean skipAuth = exchange.getAttribute(SKIP_AUTH_ATTR);
        if (Boolean.TRUE.equals(skipAuth)) {
            return chain.filter(exchange);
        }

        Object userIdObj = exchange.getAttribute(USER_ID_ATTR);
        Object tenantIdObj = exchange.getAttribute(TENANT_ID_ATTR);
        Object subjectTypeCodeObj = exchange.getAttribute(SUBJECT_TYPE_CODE_ATTR);
        if (userIdObj == null || tenantIdObj == null || subjectTypeCodeObj == null) {
            return writeForbidden(exchange, "无接口访问权限");
        }

        Long userId = toLong(userIdObj);
        Long tenantId = toLong(tenantIdObj);
        String subjectTypeCode = subjectTypeCodeObj.toString();
        if (userId == null || tenantId == null || subjectTypeCode.isBlank()) {
            return writeForbidden(exchange, "无接口访问权限");
        }

        // 提取路由元数据
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            return writeNotFound(exchange);
        }

        String serviceCode = String.valueOf(route.getMetadata().getOrDefault("serviceCode", route.getId()));
        String httpMethod = exchange.getRequest().getMethod().name();
        // 路径判定只读共享规范化路径（T-ACCESS-181）：authenticated-only 清单、路由表匹配与在线回源
        // 用的是同一份，与 access-service 在线判定结论一致
        String path = PathNormalizationFilter.normalizedPath(exchange);
        // 已完成 AuthTokenFilter + TenantGateFilter 身份与租户门禁，命中 authenticated-only 清单的无状态辅助端点直接放行
        if (isAuthenticatedOnlyPath(path)) {
            return chain.filter(exchange);
        }
        String clientIp = resolveClientIp(exchange);
        AdmissionRequest request = new AdmissionRequest(serviceCode, httpMethod, path, clientIp,
            subjectTypeCode, String.valueOf(userId), userId, tenantId);

        // 失效标记 / 在途去重用带租户与层的键（identifier 不含租户，直接复用会跨租户、跨层串扰）；
        // CacheService 自行组装含租户前缀的完整缓存键
        MarkerKey routesKey = InterfaceSnapshotCacheKeys.routesKey(tenantId, serviceCode);
        MarkerKey candidatesKey = InterfaceSnapshotCacheKeys.candidatesKey(tenantId, subjectTypeCode, userId, serviceCode);

        // 两层各自判断命中可用性：缺失、被标记或过期只重载该层，另一层照常复用
        AdmissionRoutesSnapshot routes = usable(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, routesKey,
            snapshot -> isFresh(snapshot.source().expiresAt()));
        InterfaceAdmissionCandidatesResp candidates = usable(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES,
            candidatesKey, snapshot -> isFresh(snapshot.expiresAt()));
        if (routes != null && candidates != null) {
            return decide(exchange, chain, routes, candidates, request);
        }

        // 任一层未命中：回源拉取缺失的层，整段加载流程置于 5 秒全链路硬截止内
        // switchIfEmpty 置于 flatMap 之前：将"快照为空"转为异常，避免 decide() 返回 Mono<Void>
        // （天然 empty）时误触发 switchIfEmpty → 重复写错误响应
        return loadLayersWithinDeadline(routes, candidates, routesKey, candidatesKey, request)
            .switchIfEmpty(Mono.error(new EmptyAdmissionSnapshotException()))
            .flatMap(layers -> decide(exchange, chain, layers.routes(), layers.candidates(), request))
            .onErrorResume(EmptyAdmissionSnapshotException.class, e ->
                // 回源 data=null：服务端错误信封（20070/20071 等）→ 配置故障 503，不伪装用户无权限
                writeServiceUnavailable(exchange, "鉴权配置故障"))
            .onErrorResume(MalformedAdmissionSnapshotException.class, e ->
                // 服务端下发的快照无法使用（路由无法编译等）→ 配置故障 503
                writeServiceUnavailable(exchange, "鉴权配置故障"))
            .onErrorResume(StaleLoadDiscardedException.class, e -> {
                // 显式失效并发——固定 fail-closed 503（权限主动撤销 > 服务不可达兜底）
                log.warn("Discarded stale admission snapshot load after invalidation (routesKey={}, candidatesKey={})",
                    routesKey, candidatesKey);
                return writeServiceUnavailable(exchange, "鉴权服务暂时不可用");
            })
            .onErrorResume(DeadlineExceededException.class, e ->
                writeServiceUnavailable(exchange, "鉴权服务暂时不可用"))
            .onErrorResume(AccessServiceUnreachableException.class, e -> {
                // 固定 fail-closed
                unreachableSnapshotCounter.increment();
                fallbackClosedDeniedCounter.increment();
                log.warn("Access-service unreachable (routesKey={}, candidatesKey={}), fail-closed denying request: {}",
                    routesKey, candidatesKey, e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
                return writeServiceUnavailable(exchange, "鉴权服务暂时不可用");
            })
            // 非远端不可达异常（代码 bug / DTO 兼容等）固定 fail-closed
            .onErrorResume(e -> {
                log.error("Unexpected error during admission check (routesKey={}, candidatesKey={}), failing closed",
                    routesKey, candidatesKey, e);
                return writeServiceUnavailable(exchange, "鉴权服务暂时不可用");
            });
    }

    private boolean isAuthenticatedOnlyPath(String path) {
        if (path == null || authenticatedOnlyPaths.isEmpty()) {
            return false;
        }
        for (String pattern : authenticatedOnlyPaths) {
            if (pattern != null && (pattern.equals(path) || AUTHENTICATED_ONLY_MATCHER.match(pattern, path))) {
                return true;
            }
        }
        return false;
    }

    /** 缓存命中可用性预检：失效代际之外补快照时效检查（过期条目按 miss 重载，不硬 503）。 */
    private static boolean isFresh(LocalDateTime expiresAt) {
        return expiresAt != null && LocalDateTime.now().isBefore(expiresAt);
    }

    /**
     * 取一层可用的缓存值。
     * <p>
     * 命中但已被显式失效（perm:invalidate 已到达）或快照自身已过期（缓存 TTL 与服务端 expiresAt
     * 起点差＝回源延迟，缓存尾部存在"缓存仍在、快照已过期"窗口）：驱逐后按未命中回源重载——
     * 过期是自然的 miss 语义，不是终端 503。
     * </p>
     */
    private <V> V usable(CacheCatalogEntry<V> catalog, MarkerKey key, Predicate<V> fresh) {
        V cached = cacheService.get(catalog, key.tenantId(), key.identifier());
        if (cached == null) {
            return null;
        }
        if (!invalidationMarker.contains(key) && fresh.test(cached)) {
            return cached;
        }
        cacheService.evict(catalog, key.tenantId(), key.identifier());
        return null;
    }

    /**
     * 本地判定四态分发：ALLOW 放行 / FALLBACK 调 interface-admission 在线判定 /
     * DENY 拒绝 / CONFIG_FAULT 503（N14 路由歧义与 N22 版本/时效失败）。
     */
    private Mono<Void> decide(ServerWebExchange exchange, GatewayFilterChain chain,
                              AdmissionRoutesSnapshot routes, InterfaceAdmissionCandidatesResp candidates,
                              AdmissionRequest request) {
        Decision decision = admissionMatcher.match(routes, candidates, request.tenantId(), request.subjectTypeCode(),
            request.subjectExternalId(), request.serviceCode(), request.httpMethod(), request.path(),
            request.clientIp(), LocalDateTime.now());
        localDecisionCounters.get(decision).increment();
        return switch (decision) {
            case ALLOW -> chain.filter(exchange);
            case DENY -> writeForbidden(exchange, "无接口访问权限");
            case CONFIG_FAULT -> writeServiceUnavailable(exchange, "鉴权配置故障");
            case FALLBACK -> fallbackOnlineAdmission(exchange, chain, request);
        };
    }

    /**
     * 回退在线准入判定：存在不可本地评估的候选（不可下发的条件、上下文子行）且无其他通过分支时
     * 同步调 interface-admission（按相同规则与可信环境在线求值，N11）。
     * <p>
     * access-service 不可达或返回错误信封（data=null，含 20070/20071 配置故障）固定
     * fail-closed 503（T-ACCESS-008 形态沿承）。
     * </p>
     */
    private Mono<Void> fallbackOnlineAdmission(ServerWebExchange exchange, GatewayFilterChain chain,
                                               AdmissionRequest request) {
        return wrapRemoteErrors(permissionClient.interfaceAdmission(
                request.subjectTypeCode(), request.userId(), request.serviceCode(), request.httpMethod(),
                request.path(), request.clientIp(), request.tenantId()))
            .flatMap(result -> {
                InterfaceAdmissionResp data = result != null ? result.getData() : null;
                if (data == null) {
                    // 服务端错误信封（配置故障/技术故障）→ fail-closed 503
                    return writeServiceUnavailable(exchange, "鉴权配置故障");
                }
                if ("MAY_ENTER".equals(data.decision())) {
                    return chain.filter(exchange);
                }
                String reason = data.reason() != null ? data.reason() : "无接口访问权限";
                return writeForbidden(exchange, reason);
            })
            // 固定 fail-closed
            .onErrorResume(AccessServiceUnreachableException.class, e -> {
                unreachableAdmissionCounter.increment();
                fallbackClosedDeniedCounter.increment();
                log.warn("Access-service unreachable in online admission fallback ({}), fail-closed: {}",
                    request.serviceCode(), e.getCause() == null ? e.getMessage() : e.getCause().getMessage());
                return writeServiceUnavailable(exchange, "鉴权服务暂时不可用");
            })
            // 非远端异常固定 fail-closed
            .onErrorResume(e -> {
                log.error("Unexpected error in online admission fallback (serviceCode={}), failing closed",
                    request.serviceCode(), e);
                return writeServiceUnavailable(exchange, "鉴权服务暂时不可用");
            });
    }

    /**
     * 提取请求 clientIp：直接采用 Gateway 自身观测的 remoteAddr（单一可信来源，T-GW-008）。
     * <p>
     * 外部 X-Forwarded-For / X-Real-IP 已由 HeaderCleanFilter 清洗且不以头为评估输入——
     * 即使清洗配置被误删，网关自评也不采信可伪造头；下游 access-service 消费
     * Gateway 重建的 XFF（值同为本观测值）。
     * </p>
     * 用于网关本地 CEL 条件求值（{@code request.ip}）与在线回源判定上下文，两处取值相同。
     */
    private String resolveClientIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        return remote != null && remote.getAddress() != null ? remote.getAddress().getHostAddress() : null;
    }

    /**
     * 将远端 WebClient 调用中仅"不可达"类异常包装为 {@link AccessServiceUnreachableException}。
     * <p>
     * 仅 WebClientRequestException（连接/超时）、5xx WebClientResponseException、
     * TimeoutException 视为不可达；解码/DTO/4xx 等错误不包装，由外层 catch-all 兜底 fail-closed。
     * </p>
     */
    private <T> Mono<T> wrapRemoteErrors(Mono<T> upstream) {
        return upstream.onErrorResume(e -> {
            if (isRemoteUnreachable(e)) {
                return Mono.error(new AccessServiceUnreachableException(e));
            }
            return Mono.error(e);
        });
    }

    /**
     * 判断异常是否为 access-service 远端不可达。
     * <ul>
     *   <li>{@link WebClientRequestException}：连接拒绝 / DNS / 超时等 IO 错误</li>
     *   <li>{@link WebClientResponseException} 且 5xx：服务端错误</li>
     *   <li>{@link TimeoutException}：Reactor 超时</li>
     * </ul>
     * 其余（解码错误、4xx、本地异常等）均非"不可达"。
     */
    private boolean isRemoteUnreachable(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof WebClientRequestException) {
                return true;
            }
            if (current instanceof WebClientResponseException wcre) {
                return wcre.getStatusCode().is5xxServerError();
            }
            if (current instanceof TimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * 在 5 秒全链路硬截止内补齐缺失的层。
     * <p>
     * 截止时刻在进入加载流程前一次确定；缺失的层并行回源，组合流（含失效竞争触发的一次重试）整体
     * 置于 {@code Mono.timeout} 之下——两层与重试共享同一截止，不重新计时。写入缓存前再次校验截止时刻，
     * 超时的结果不写缓存直接 fail-closed。超时统一转为 {@link DeadlineExceededException} 计数后 503。
     * </p>
     */
    private Mono<AdmissionLayers> loadLayersWithinDeadline(AdmissionRoutesSnapshot cachedRoutes,
                                                           InterfaceAdmissionCandidatesResp cachedCandidates,
                                                           MarkerKey routesKey, MarkerKey candidatesKey,
                                                           AdmissionRequest request) {
        return Mono.defer(() -> {
            long deadlineNanos = System.nanoTime() + snapshotLoadDeadline.toNanos();
            Mono<AdmissionRoutesSnapshot> routes = cachedRoutes != null ? Mono.just(cachedRoutes)
                : loadRoutes(routesKey, request, true, deadlineNanos);
            Mono<InterfaceAdmissionCandidatesResp> candidates = cachedCandidates != null ? Mono.just(cachedCandidates)
                : loadCandidates(candidatesKey, request, true, deadlineNanos);
            return Mono.zip(routes, candidates, AdmissionLayers::new)
                .timeout(snapshotLoadDeadline)
                .onErrorResume(TimeoutException.class, e -> {
                    deadlineExceededCounter.increment();
                    return Mono.error(new DeadlineExceededException());
                });
        });
    }

    private Mono<AdmissionRoutesSnapshot> loadRoutes(MarkerKey key, AdmissionRequest request,
                                                     boolean retryWhenTokenInvalid, long deadlineNanos) {
        return routesRegistry.load(key, () -> {
                LoadToken token = invalidationMarker.beginLoad(key);
                // 仅对 WebClient 远端不可达错误包装为 AccessServiceUnreachableException；
                // flatMap 内部错误不做包装，由外层 catch-all 兜底 fail-closed
                return wrapRemoteErrors(permissionClient.interfaceAdmissionRoutes(
                        request.serviceCode(), request.tenantId()))
                    .flatMap(result -> compileRoutes(result, key, token, request, deadlineNanos));
            })
            .onErrorResume(StaleLoadDiscardedException.class, e -> {
                if (retryWhenTokenInvalid) {
                    // 失效竞争重试：共享同一截止时刻（deadlineNanos 原样传递，不重新计时）
                    return loadRoutes(key, request, false, deadlineNanos);
                }
                return Mono.error(e);
            });
    }

    private Mono<AdmissionRoutesSnapshot> compileRoutes(R<InterfaceAdmissionRoutesResp> result, MarkerKey key,
                                                         LoadToken token, AdmissionRequest request, long deadlineNanos) {
        InterfaceAdmissionRoutesResp snapshot = result == null ? null : result.getData();
        if (snapshot == null) {
            // data=null：服务端错误信封（配置故障/技术故障）——空流触发
            // EmptyAdmissionSnapshotException → 上层 503（不缓存、不伪装用户无权限）
            return Mono.empty();
        }
        AdmissionRoutesSnapshot compiled;
        try {
            // 写入缓存时编译一次：精确路径 HashMap + 预编译 PathPattern 列表
            compiled = AdmissionRoutesSnapshot.compile(snapshot);
        } catch (RuntimeException malformed) {
            log.warn("Admission routes snapshot cannot be compiled (service={})", request.serviceCode(), malformed);
            return Mono.error(new MalformedAdmissionSnapshotException());
        }
        return store(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, key, compiled, token, deadlineNanos);
    }

    private Mono<InterfaceAdmissionCandidatesResp> loadCandidates(MarkerKey key, AdmissionRequest request,
                                                                  boolean retryWhenTokenInvalid, long deadlineNanos) {
        return candidatesRegistry.load(key, () -> {
                LoadToken token = invalidationMarker.beginLoad(key);
                return wrapRemoteErrors(permissionClient.interfaceAdmissionCandidates(
                        request.subjectTypeCode(), request.userId(), request.serviceCode(), request.tenantId()))
                    .flatMap(result -> acceptCandidates(result, key, token, deadlineNanos));
            })
            .onErrorResume(StaleLoadDiscardedException.class, e -> {
                if (retryWhenTokenInvalid) {
                    return loadCandidates(key, request, false, deadlineNanos);
                }
                return Mono.error(e);
            });
    }

    private Mono<InterfaceAdmissionCandidatesResp> acceptCandidates(R<InterfaceAdmissionCandidatesResp> result,
                                                                     MarkerKey key, LoadToken token, long deadlineNanos) {
        InterfaceAdmissionCandidatesResp snapshot = result == null ? null : result.getData();
        if (snapshot == null) {
            // data=null：服务端错误信封——空流触发 EmptyAdmissionSnapshotException → 上层 503（不缓存）
            return Mono.empty();
        }
        return store(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, key, snapshot, token, deadlineNanos);
    }

    /**
     * 写入一层缓存（代际校验）。
     * <p>
     * 代际失效（token 过期）不写并丢弃（走重试/503）；写入成功后向失效器登记跟踪索引。
     * 截止校验先于缓存写入：超时的结果不写缓存。
     * </p>
     */
    private <V> Mono<V> store(CacheCatalogEntry<V> catalog, MarkerKey key, V value, LoadToken token,
                              long deadlineNanos) {
        if (System.nanoTime() > deadlineNanos) {
            deadlineExceededCounter.increment();
            log.warn("Admission snapshot load exceeded full-chain deadline ({}), discard without caching", key);
            return Mono.error(new DeadlineExceededException());
        }
        boolean stored = invalidationMarker.commitIfCurrent(token,
            () -> {
                cacheService.put(catalog, key.tenantId(), key.identifier(), value);
                invalidator.track(key);
            },
            () -> cacheService.evict(catalog, key.tenantId(), key.identifier()));
        return stored ? Mono.just(value) : Mono.error(new StaleLoadDiscardedException());
    }

    @Override
    public int getOrder() {
        return -60;
    }

    private Long toLong(Object obj) {
        if (obj instanceof Long) return (Long) obj;
        if (obj instanceof Number) return ((Number) obj).longValue();
        try {
            return Long.parseLong(obj.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 写 403 并留拒绝证据（T-ACCESS-164）：证据记网关本地结构化 WARN 日志（{@code GATEWAY_DENY} 前缀，
     * 可按该标记检索），不再同步调用 access-service 写租户审计表。字段逐项限长（{@link #limited}）
     * 防刷屏；响应体 requestId 与日志行同值以便关联。
     */
    private Mono<Void> writeForbidden(ServerWebExchange exchange, String message) {
        Object user = exchange.getAttribute(USER_ID_ATTR);
        Object tenant = exchange.getAttribute(TENANT_ID_ATTR);
        Long userId = user == null ? null : toLong(user);
        Long tenantId = tenant == null ? null : toLong(tenant);
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String service = route == null ? "unknown" : String.valueOf(route.getMetadata().getOrDefault("serviceCode", route.getId()));
        String requestId = String.valueOf(exchange.getAttributes().computeIfAbsent("requestId", key -> java.util.UUID.randomUUID().toString()));
        log.warn("GATEWAY_DENY requestId={}, tenantId={}, userId={}, serviceCode={}, method={}, path={}, reason={}, clientIp={}",
            limited(requestId, 64), tenantId, userId, limited(service, 128),
            exchange.getRequest().getMethod().name(),
            limited(exchange.getRequest().getURI().getRawPath(), 512), limited(message, 128),
            limited(resolveClientIp(exchange), 64));
        return writeError(exchange, HttpStatus.FORBIDDEN, 403, message);
    }

    private static String limited(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private Mono<Void> writeNotFound(ServerWebExchange exchange) {
        return writeError(exchange, HttpStatus.NOT_FOUND, 404, "服务不存在");
    }

    private Mono<Void> writeServiceUnavailable(ServerWebExchange exchange, String message) {
        return writeError(exchange, HttpStatus.SERVICE_UNAVAILABLE, 503, message);
    }

    private Mono<Void> writeError(ServerWebExchange exchange, HttpStatus httpStatus,
                                   int code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(httpStatus);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        GatewayResponse resp = GatewayResponse.error(code, message);
        Object requestId = exchange.getAttribute("requestId");
        if (requestId != null) {
            resp.setRequestId(requestId.toString());
            // traceId 与 requestId 同值别名（T-PERM-021 F1.d 外评处置：对齐 GlobalExceptionHandler，
            // NON_NULL 下缺省即字段消失，403/503 路径不落单）
            resp.setTraceId(requestId.toString());
        }

        try {
            byte[] bytes = objectMapper.writeValueAsBytes(resp);
            DataBuffer buffer = response.bufferFactory().wrap(bytes);
            return response.writeWith(Mono.just(buffer));
        } catch (JacksonException e) {
            return response.setComplete();
        }
    }

    /** 一次请求的判定输入（两层加载与在线回源共用同一份）。 */
    private record AdmissionRequest(String serviceCode, String httpMethod, String path, String clientIp,
                                    String subjectTypeCode, String subjectExternalId, Long userId, Long tenantId) {}

    /** 两层都已就绪的判定输入。 */
    private record AdmissionLayers(AdmissionRoutesSnapshot routes, InterfaceAdmissionCandidatesResp candidates) {}

    /**
     * access-service 远端不可达异常。
     * <p>
     * 仅包装 WebClient / 网络超时 / 远端 5xx 等明确不可达错误；
     * 其他异常（代码 bug、DTO 兼容等）不应包装。不可达固定 fail-closed。
     * </p>
     */
    static class AccessServiceUnreachableException extends RuntimeException {
        AccessServiceUnreachableException(Throwable cause) {
            super(cause);
        }
    }

    private static class StaleLoadDiscardedException extends RuntimeException {
    }

    /** 回源返回空数据（R.data=null，服务端错误信封）时抛出，触发 503 配置故障响应 */
    private static class EmptyAdmissionSnapshotException extends RuntimeException {
    }

    /** 服务端下发的快照无法在网关使用（路由表无法编译）时抛出，触发 503 配置故障响应 */
    private static class MalformedAdmissionSnapshotException extends RuntimeException {
    }

    /** 快照加载超过 5 秒全链路硬截止（含写入前截止校验失败），固定 fail-closed 503 */
    static class DeadlineExceededException extends RuntimeException {
    }
}
