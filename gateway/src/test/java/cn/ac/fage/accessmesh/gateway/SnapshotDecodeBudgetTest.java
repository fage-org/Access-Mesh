package cn.ac.fage.accessmesh.gateway;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.config.WebClientConfig;
import cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher.Decision;
import cn.ac.fage.accessmesh.gateway.service.PermissionClient;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static cn.ac.fage.accessmesh.gateway.support.PermissionFilterTestSupport.utcMatcher;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 准入快照经真实 HTTP 客户端解码的边界：解码字节上限，以及旧版快照的解码兼容。 */
class SnapshotDecodeBudgetTest {
    @Test
    void should_rejectSnapshotAboveClientDecodeBudget_overRealHttp() throws Exception {
        var routes = IntStream.range(0, 1000).mapToObj(i -> new InterfaceAdmissionSnapshotResp.RouteEntry(
            "POST", "/api/report/" + "r".repeat(200) + i, new AdmissionRequirement("REPORT", "VIEW"))).toList();
        var now = LocalDateTime.of(2026, 9, 29, 0, 0);
        var snapshot = new InterfaceAdmissionSnapshotResp(InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION,
            1L, new InterfaceAdmissionSnapshotResp.Subject("USER", "1"), "reports", now, now.plusSeconds(10),
            1, routes, List.of(), "OPERATION_ADMISSION", true, "UTC");
        byte[] body = JsonMapper.builder().configureForJackson2().findAndAddModules().build().writeValueAsBytes(R.ok(snapshot));
        assertThat(body.length).isGreaterThan(256 * 1024);
        Files.writeString(Path.of("target", "t-perm-093-snapshot-wire-size.txt"), Integer.toString(body.length));
        HttpServer server = serving(body);
        try {
            GatewayProperties properties = new GatewayProperties();
            properties.getPermission().setServiceUrl("http://127.0.0.1:" + server.getAddress().getPort());
            PermissionClient client = new PermissionClient(new WebClientConfig().loadBalancedWebClientBuilder(), properties);
            assertThatThrownBy(() -> client.interfaceAdmissionSnapshot("USER", 1L, "reports", 1L).block(Duration.ofSeconds(5)))
                .hasStackTraceContaining("Exceeded limit on max bytes to buffer");
        } finally { server.stop(0); }
    }

    @Test
    void should_decodeLegacyTransitionalSnapshot_withoutConditionIdentity_overRealHttp() throws Exception {
        // T-ACCESS-175 过渡期快照（schemaVersion=2）：带旧字段 conditionRules、没有条件身份字段。
        // 当前 DTO 已删掉 conditionRules——旧版快照必须仍能解码（升级顺序为先网关后 access-service）
        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("resourceTypeCode", "REPORT");
        candidate.put("operationCode", "VIEW");
        candidate.put("conditionId", null);
        candidate.put("gatewayEvaluable", true);
        candidate.put("candidateKind", "ALL");
        candidate.put("conditionRules", null);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("schemaVersion", InterfaceAdmissionSnapshotResp.TRANSITIONAL_SCHEMA_VERSION);
        data.put("tenantId", 1);
        data.put("serviceCode", "reports");
        data.put("generatedAt", LocalDateTime.now().minusSeconds(1).toString());
        data.put("expiresAt", LocalDateTime.now().plusSeconds(60).toString());
        data.put("configGeneration", 42);
        data.put("routes", List.of(Map.of("httpMethod", "POST", "pathPattern", "/api/report/list",
            "requiredPermission", Map.of("resourceTypeCode", "REPORT", "operationCode", "VIEW"))));
        data.put("operationCandidates", List.of(candidate));
        data.put("authorizationStage", "OPERATION_ADMISSION");
        data.put("finalCheckRequired", true);
        byte[] body = JsonMapper.builder().configureForJackson2().findAndAddModules().build()
            .writeValueAsBytes(Map.of("code", 200, "message", "success", "data", data));

        HttpServer server = serving(body);
        try {
            GatewayProperties properties = new GatewayProperties();
            properties.getPermission().setServiceUrl("http://127.0.0.1:" + server.getAddress().getPort());
            PermissionClient client = new PermissionClient(new WebClientConfig().loadBalancedWebClientBuilder(), properties);

            InterfaceAdmissionSnapshotResp decoded = client.interfaceAdmissionSnapshot("USER", 1L, "reports", 1L)
                .block(Duration.ofSeconds(5)).getData();

            assertThat(decoded.schemaVersion()).isEqualTo(InterfaceAdmissionSnapshotResp.TRANSITIONAL_SCHEMA_VERSION);
            assertThat(decoded.conditionTimeZone()).as("旧版快照没有条件时区字段").isNull();
            OperationCandidateEntry entry = decoded.operationCandidates().getFirst();
            assertThat(entry.conditionKind()).as("旧版快照没有条件身份字段").isNull();
            assertThat(entry.conditionExpression()).isNull();
            assertThat(entry.conditionId()).isNull();
            assertThat(entry.gatewayEvaluable()).isTrue();
            assertThat(entry.candidateKind()).isEqualTo("ALL");
            // 按过渡口径仍识别为无条件分支
            assertThat(utcMatcher().match(decoded, "reports", "POST", "/api/report/list", null, LocalDateTime.now()))
                .isEqualTo(Decision.ALLOW);
        } finally { server.stop(0); }
    }

    /** 起一个回环 HTTP 服务，对任何请求回给定响应体。 */
    private static HttpServer serving(byte[] body) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
        server.start();
        return server;
    }
}
