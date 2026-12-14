package cn.ac.fage.accessmesh.gateway;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.config.WebClientConfig;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 准入两层快照经真实 HTTP 客户端解码的边界（T-ACCESS-181）：路由表的解码字节上限，
 * 以及线格式（时效为不带偏移的 ISO-8601 本地时间）经真实解码仍是同一时间。
 */
class SnapshotDecodeBudgetTest {

    private static final String ROUTES_PATH = "/api/access/auth/interface-admission-routes";
    private static final String CANDIDATES_PATH = "/api/access/auth/interface-admission-candidates";

    @Test
    void should_rejectRoutesSnapshotAboveClientDecodeBudget_overRealHttp() throws Exception {
        List<RouteEntry> routes = IntStream.range(0, 1000).mapToObj(i -> new RouteEntry(
            "POST", "/api/report/" + "r".repeat(200) + i, new AdmissionRequirement("REPORT", "VIEW"))).toList();
        InterfaceAdmissionRoutesResp snapshot = new InterfaceAdmissionRoutesResp(
            InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION, 1L, "reports",
            LocalDateTime.of(2026, 9, 29, 0, 0), LocalDateTime.of(2026, 9, 29, 0, 0, 10), 1, routes,
            "OPERATION_ADMISSION");
        byte[] body = JsonMapper.builder().configureForJackson2().findAndAddModules().build()
            .writeValueAsBytes(R.ok(snapshot));
        assertThat(body.length).isGreaterThan(256 * 1024);
        Files.writeString(Path.of("target", "t-perm-093-snapshot-wire-size.txt"), Integer.toString(body.length));
        HttpServer server = serving(Map.of(ROUTES_PATH, body));
        try {
            assertThatThrownBy(() -> client(server).interfaceAdmissionRoutes("reports", 1L).block(Duration.ofSeconds(5)))
                .hasStackTraceContaining("Exceeded limit on max bytes to buffer");
        } finally { server.stop(0); }
    }

    /**
     * 服务端线格式：两层时效字段都是不带偏移的 ISO-8601 本地时间（可带小数秒）。网关经真实 HTTP
     * 解码后得到同一时间，用它做时效门禁；两层各走各的端点路径。
     */
    @Test
    void should_decodeBothLayersOverRealHttp_keepingLocalDateTimes() throws Exception {
        Map<String, Object> route = new LinkedHashMap<>();
        route.put("httpMethod", "POST");
        route.put("pathPattern", "/api/report/list");
        route.put("requiredPermission", Map.of("resourceTypeCode", "REPORT", "operationCode", "VIEW"));
        Map<String, Object> routesData = new LinkedHashMap<>();
        routesData.put("schemaVersion", 4);
        routesData.put("tenantId", 1);
        routesData.put("serviceCode", "reports");
        routesData.put("generatedAt", "2026-12-13T02:00:00");
        routesData.put("expiresAt", "2026-12-13T02:00:10.123456");
        routesData.put("configGeneration", 42);
        routesData.put("routes", List.of(route));
        routesData.put("authorizationStage", "OPERATION_ADMISSION");

        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("resourceTypeCode", "REPORT");
        candidate.put("operationCode", "VIEW");
        candidate.put("conditionId", null);
        candidate.put("gatewayEvaluable", true);
        candidate.put("candidateKind", "ALL");
        candidate.put("conditionKind", "UNCONDITIONAL");
        candidate.put("conditionExpression", null);
        Map<String, Object> candidatesData = new LinkedHashMap<>();
        candidatesData.put("schemaVersion", 4);
        candidatesData.put("tenantId", 1);
        candidatesData.put("subject", Map.of("subjectTypeCode", "USER", "subjectExternalId", "1"));
        candidatesData.put("serviceCode", "reports");
        candidatesData.put("generatedAt", "2026-12-13T02:00:00");
        candidatesData.put("expiresAt", "2026-12-13T02:00:10");
        candidatesData.put("operationCandidates", List.of(candidate));
        candidatesData.put("authorizationStage", "OPERATION_ADMISSION");
        candidatesData.put("finalCheckRequired", true);
        candidatesData.put("conditionTimeZone", "UTC");

        List<String> requestedPaths = new ArrayList<>();
        HttpServer server = serving(Map.of(
            ROUTES_PATH, envelope(routesData),
            CANDIDATES_PATH, envelope(candidatesData)), requestedPaths);
        try {
            PermissionClient permissionClient = client(server);

            InterfaceAdmissionRoutesResp routes = permissionClient.interfaceAdmissionRoutes("reports", 1L)
                .block(Duration.ofSeconds(5)).getData();
            InterfaceAdmissionCandidatesResp candidates = permissionClient.interfaceAdmissionCandidates("USER", 1L, "reports", 1L)
                .block(Duration.ofSeconds(5)).getData();

            assertThat(routes.schemaVersion()).isEqualTo(InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION);
            assertThat(routes.generatedAt()).isEqualTo(LocalDateTime.of(2026, 12, 13, 2, 0));
            assertThat(routes.expiresAt()).isEqualTo(LocalDateTime.of(2026, 12, 13, 2, 0, 10, 123_456_000));
            assertThat(routes.routes()).containsExactly(
                new RouteEntry("POST", "/api/report/list", new AdmissionRequirement("REPORT", "VIEW")));

            assertThat(candidates.schemaVersion()).isEqualTo(InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION);
            assertThat(candidates.expiresAt()).isEqualTo(LocalDateTime.of(2026, 12, 13, 2, 0, 10));
            assertThat(candidates.subject().subjectExternalId()).isEqualTo("1");
            assertThat(candidates.conditionTimeZone()).isEqualTo("UTC");
            assertThat(candidates.operationCandidates()).singleElement()
                .satisfies(entry -> assertThat(entry.conditionKind())
                    .isEqualTo(InterfaceAdmissionCandidatesResp.OperationCandidateEntry.CONDITION_UNCONDITIONAL));

            // 两层各请求各的端点；旧的合并快照端点不再被调用
            assertThat(requestedPaths).containsExactly(ROUTES_PATH, CANDIDATES_PATH);
        } finally { server.stop(0); }
    }

    private static byte[] envelope(Map<String, Object> data) throws Exception {
        return JsonMapper.builder().configureForJackson2().findAndAddModules().build()
            .writeValueAsBytes(Map.of("code", 200, "message", "success", "data", data));
    }

    private static PermissionClient client(HttpServer server) {
        GatewayProperties properties = new GatewayProperties();
        properties.getPermission().setServiceUrl("http://127.0.0.1:" + server.getAddress().getPort());
        return new PermissionClient(new WebClientConfig().loadBalancedWebClientBuilder(), properties);
    }

    /** 起一个回环 HTTP 服务，按请求路径回给定响应体，并记录收到的路径。 */
    private static HttpServer serving(Map<String, byte[]> bodies, List<String> requestedPaths) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = bodies.get(path);
            if (body == null) {
                requestedPaths.add(path);
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            requestedPaths.add(path);
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        return server;
    }

    private static HttpServer serving(Map<String, byte[]> bodies) throws Exception {
        return serving(bodies, new ArrayList<>());
    }
}
