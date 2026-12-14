package cn.ac.fage.accessmesh.gateway.support;

import cn.ac.fage.accessmesh.common.cache.CacheProperties;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.cache.DefaultCacheService;
import cn.ac.fage.accessmesh.common.cache.impl.CaffeineLocalCacheStore;
import cn.ac.fage.accessmesh.gateway.cache.AdmissionRoutesSnapshot;
import cn.ac.fage.accessmesh.gateway.cache.GatewayCacheCatalog;
import cn.ac.fage.accessmesh.gateway.cache.InvalidationMarker;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheInvalidator;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotCacheKeys.MarkerKey;
import cn.ac.fage.accessmesh.gateway.cache.InterfaceSnapshotLoadRegistry;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.filter.PermissionFilter;
import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 只复用权限过滤器测试的响应与属性安排，路由、请求和身份由消费者显式提供。 */
public final class PermissionFilterTestSupport {
    private PermissionFilterTestSupport() {}

    /** 共享 CEL 运行时的本地匹配器（条件时区由准入快照单源下发）。 */
    public static InterfaceAdmissionMatcher utcMatcher() {
        return new InterfaceAdmissionMatcher(CelConditionRuntime.create(CelRuntimeOptions.defaults()));
    }

    public static ServerWebExchange routedExchange(MockServerHttpRequest request, Route route,
                                                   Long tenantId, Long userId, String subjectTypeCode) {
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());
        when(response.setStatusCode(any())).thenReturn(true);
        when(response.bufferFactory()).thenReturn(new DefaultDataBufferFactory());
        when(response.writeWith(any())).thenReturn(Mono.empty());
        when(response.setComplete()).thenReturn(Mono.empty());
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("userId", userId);
        attributes.put("tenantId", tenantId);
        attributes.put("subjectTypeCode", subjectTypeCode);
        attributes.put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);
        ServerWebExchange exchange = mock(ServerWebExchange.class);
        when(exchange.getRequest()).thenReturn(request);
        when(exchange.getResponse()).thenReturn(response);
        when(exchange.getAttribute(anyString())).thenAnswer(inv -> attributes.get(inv.getArgument(0)));
        when(exchange.getAttributes()).thenReturn(attributes);
        return exchange;
    }

    /**
     * 操作准入过滤器的组合夹具（T-ACCESS-181）：两层本地缓存、失效标记、在途登记与失效器都是真实对象，
     * 远端客户端与后续链是 mock；默认服务 {@code example-service}、路由 {@code GET /api/test → EXAMPLE:VIEW}。
     */
    public static final class Fixture {
        public static final Long TENANT_ID = 1L;
        public static final Long USER_ID = 10L;
        public static final String SUBJECT_TYPE_CODE = "USER";
        public static final String SERVICE_CODE = "example-service";
        public static final AdmissionRequirement EXAMPLE_VIEW = new AdmissionRequirement("EXAMPLE", "VIEW");

        public final PermissionClient permissionClient = mock(PermissionClient.class);
        public final CacheService cacheService;
        public final InvalidationMarker marker = new InvalidationMarker();
        public final InterfaceSnapshotLoadRegistry<MarkerKey, AdmissionRoutesSnapshot> routesRegistry =
            new InterfaceSnapshotLoadRegistry<>();
        public final InterfaceSnapshotLoadRegistry<MarkerKey, InterfaceAdmissionCandidatesResp> candidatesRegistry =
            new InterfaceSnapshotLoadRegistry<>();
        public final InterfaceSnapshotCacheInvalidator invalidator;
        public final GatewayFilterChain chain = mock(GatewayFilterChain.class);
        public final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        public final JsonMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

        public Fixture() {
            cacheService = new DefaultCacheService(null,
                new CaffeineLocalCacheStore(objectMapper, null, new CacheProperties()), new CacheProperties());
            invalidator = new InterfaceSnapshotCacheInvalidator(cacheService, marker, routesRegistry, candidatesRegistry,
                new CacheProperties());
            when(chain.filter(any())).thenReturn(Mono.empty());
        }

        public PermissionFilter filter(Duration deadline) {
            GatewayProperties properties = new GatewayProperties();
            properties.getPermission().setSnapshotLoadDeadline(deadline);
            return new PermissionFilter(permissionClient, utcMatcher(), cacheService, marker, routesRegistry,
                candidatesRegistry, invalidator, properties, objectMapper, meterRegistry);
        }

        /** 默认主体（用户 10）在默认服务上的请求；路径按原样给出，可带矩阵参数、尾斜杠等写法。 */
        public ServerWebExchange exchange(String path) {
            return exchange(path, TENANT_ID, USER_ID, SERVICE_CODE);
        }

        public ServerWebExchange exchange(String path, Long tenantId, Long userId, String serviceCode) {
            // 经 URI 构造请求：字符串模板形态会按需再编码，测不到原始请求路径里的转义写法。
            // 带主机名拼绝对地址：与服务器一致（scheme://主机 + 原始请求目标）——裸写 //api/test
            // 会被 java.net.URI 当成「主机 api、路径 /test」，测不到开头的重复斜杠
            if (!path.startsWith("/")) {
                throw new IllegalArgumentException("path must start with '/': " + path);
            }
            MockServerHttpRequest request = MockServerHttpRequest.method(HttpMethod.GET, URI.create("http://localhost" + path))
                .build();
            return routedExchange(request, route(serviceCode), tenantId, userId, SUBJECT_TYPE_CODE);
        }

        /** 默认主体在默认服务上的请求，带网关观测到的客户端地址（CEL 条件 {@code request.ip} 的取值）。 */
        public ServerWebExchange exchangeFromClient(String clientIp) {
            MockServerHttpRequest.BaseBuilder<?> request =
                MockServerHttpRequest.method(HttpMethod.GET, URI.create("http://localhost/api/test"));
            if (clientIp != null) {
                request = request.remoteAddress(new InetSocketAddress(clientIp, 40000));
            }
            return routedExchange(request.build(), route(SERVICE_CODE), TENANT_ID, USER_ID, SUBJECT_TYPE_CODE);
        }

        private static Route route(String serviceCode) {
            return Route.async()
                .id(serviceCode + "-route")
                .uri(URI.create("lb://" + serviceCode))
                .metadata("serviceCode", serviceCode)
                .predicate(exchange -> true)
                .build();
        }

        public MarkerKey routesKey() {
            return InterfaceSnapshotCacheKeys.routesKey(TENANT_ID, SERVICE_CODE);
        }

        public MarkerKey candidatesKey() {
            return InterfaceSnapshotCacheKeys.candidatesKey(TENANT_ID, SUBJECT_TYPE_CODE, USER_ID, SERVICE_CODE);
        }

        /** 路由表线格式快照：时效 60 秒。 */
        public InterfaceAdmissionRoutesResp routesResp(RouteEntry... entries) {
            LocalDateTime now = LocalDateTime.now();
            return new InterfaceAdmissionRoutesResp(InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, TENANT_ID,
                SERVICE_CODE, now, now.plusSeconds(60), 0L, List.of(entries), "OPERATION_ADMISSION");
        }

        /** 候选线格式快照：默认主体、时效 60 秒。 */
        public InterfaceAdmissionCandidatesResp candidatesResp(OperationCandidateEntry... entries) {
            return candidatesResp(String.valueOf(USER_ID), entries);
        }

        /** 候选线格式快照：给定主体外部标识（候选必须回显请求的主体，否则网关判配置故障）、时效 60 秒。 */
        public InterfaceAdmissionCandidatesResp candidatesResp(String subjectExternalId,
                                                               OperationCandidateEntry... entries) {
            LocalDateTime now = LocalDateTime.now();
            return new InterfaceAdmissionCandidatesResp(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION,
                TENANT_ID, new InterfaceAdmissionCandidatesResp.Subject(SUBJECT_TYPE_CODE, subjectExternalId),
                SERVICE_CODE, now, now.plusSeconds(60), List.of(entries), "OPERATION_ADMISSION", true, "UTC");
        }

        /** 默认路由表（GET /api/test → EXAMPLE:VIEW）。 */
        public InterfaceAdmissionRoutesResp defaultRoutes() {
            return routesResp(new RouteEntry("GET", "/api/test", EXAMPLE_VIEW));
        }

        /** 无条件 ALL 候选（可按操作码区分不同批次，用来断言「换成了新快照」）。 */
        public OperationCandidateEntry unconditional(String operationCode) {
            return new OperationCandidateEntry("EXAMPLE", operationCode, null, true, "ALL",
                OperationCandidateEntry.CONDITION_UNCONDITIONAL, null);
        }

        /** 默认两层：路由 GET /api/test → EXAMPLE:VIEW，候选为给定分支。 */
        public void cacheLayers(OperationCandidateEntry... entries) {
            cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, TENANT_ID, SERVICE_CODE,
                AdmissionRoutesSnapshot.compile(defaultRoutes()));
            cacheService.put(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, TENANT_ID,
                candidatesKey().identifier(), candidatesResp(entries));
        }

        public AdmissionRoutesSnapshot cachedRoutes() {
            return cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_ROUTES, TENANT_ID, SERVICE_CODE);
        }

        public InterfaceAdmissionCandidatesResp cachedCandidates() {
            return cacheService.get(GatewayCacheCatalog.INTERFACE_ADMISSION_CANDIDATES, TENANT_ID,
                candidatesKey().identifier());
        }

        /** 订阅过滤器并等待终止信号，返回写入的 HTTP 状态；放行时没有写状态，返回 null。 */
        public HttpStatus statusAfter(PermissionFilter filter, ServerWebExchange exchange) {
            AtomicReference<HttpStatus> status = new AtomicReference<>();
            when(exchange.getResponse().setStatusCode(any())).thenAnswer(invocation -> {
                status.set(invocation.getArgument(0));
                return true;
            });
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            filter.filter(exchange, chain).subscribe(__ -> { }, e -> { error.set(e); done.countDown(); },
                done::countDown);
            try {
                if (!done.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("filter did not terminate within 5 seconds");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
            if (error.get() != null) {
                throw new AssertionError("Filter Mono errored", error.get());
            }
            return status.get();
        }
    }
}
