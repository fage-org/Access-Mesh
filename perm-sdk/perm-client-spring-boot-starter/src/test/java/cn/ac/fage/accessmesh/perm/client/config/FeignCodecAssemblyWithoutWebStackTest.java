package cn.ac.fage.accessmesh.perm.client.config;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.perm.client.feign.PermissionFeignClient;
import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SDK Feign 编解码装配回归：无 Servlet/WebFlux 运行栈时，子上下文的 JSON 编解码自洽。
 * Cloud 5 的客户端转换器通过 PermFeignClientsConfiguration 的局部 customizer 配置；
 * Jackson 3 内建 Java time 支持，不向宿主创建全局 mapper 或引入 Web 运行栈。
 */
class FeignCodecAssemblyWithoutWebStackTest {

    private static final List<Request> CAPTURED = new ArrayList<>();

    /** 最小合法路由表应答（时效字段为 LocalDateTime）——路由表端点返回 R&lt;InterfaceAdmissionRoutesResp&gt;。 */
    private static final String ROUTES_JSON = """
        {"code":200,"message":"success","data":{"schemaVersion":4,"tenantId":7,
        "serviceCode":"reports","generatedAt":"2026-10-15T08:30:00","expiresAt":"2026-10-15T09:30:00",
        "configGeneration":42,"routes":[{"httpMethod":"POST","pathPattern":"/api/reports/export",
        "requiredPermission":{"resourceTypeCode":"REPORT","operationCode":"EXPORT"}}],
        "authorizationStage":"OPERATION_ADMISSION"},"requestId":"r","traceId":"t"}
        """;

    /** 最小合法候选应答——候选端点返回 R&lt;InterfaceAdmissionCandidatesResp&gt;，与路由表同协议版本。 */
    private static final String CANDIDATES_JSON = """
        {"code":200,"message":"success","data":{"schemaVersion":4,"tenantId":7,
        "subject":{"subjectTypeCode":"LOCAL_USER","subjectExternalId":"u-1"},"serviceCode":"reports",
        "generatedAt":"2026-10-15T08:30:00","expiresAt":"2026-10-15T09:30:00",
        "operationCandidates":[{"resourceTypeCode":"REPORT","operationCode":"EXPORT","conditionId":null,
        "gatewayEvaluable":true,"candidateKind":"INSTANCE","conditionKind":"MANAGED",
        "conditionExpression":"cidrMatch(request.ip, ['10.0.0.0/8'])"}],
        "authorizationStage":"OPERATION_ADMISSION","finalCheckRequired":true,"conditionTimeZone":"UTC"},
        "requestId":"r","traceId":"t"}
        """;

    @Configuration(proxyBeanMethods = false)
    @EnableFeignClients(clients = PermissionFeignClient.class)
    static class HostConfig {

        /** 捕获出站请求并按端点以最小合法 JSON 应答（经 beansOfTypeIncludingAncestors 供子上下文使用）。 */
        @Bean
        feign.Client capturingClient() {
            return (request, options) -> {
                CAPTURED.add(request);
                byte[] body = (request.url().endsWith("/interface-admission-candidates") ? CANDIDATES_JSON : ROUTES_JSON)
                    .getBytes(StandardCharsets.UTF_8);
                return Response.builder().request(request).status(200).reason("OK")
                    .headers(Map.of("Content-Type", List.of("application/json")))
                    .body(new ByteArrayInputStream(body), body.length)
                    .build();
            };
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class,
            FeignAutoConfiguration.class))
        .withUserConfiguration(HostConfig.class);

    @BeforeEach
    void clearCaptured() {
        CAPTURED.clear();
    }

    @Test
    @DisplayName("无 Web 栈宿主：checkAuth JSON body 编码 + 两层快照时间字段解码均自洽（旧实现下失败）")
    void jsonCodecSelfSufficientWithoutWebStack() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            PermissionFeignClient client = context.getBean(PermissionFeignClient.class);
            // 编码路径：JSON body 经 SDK 子上下文 converters 序列化
            var check = client.checkAuth(
                new AuthCheckReq("LOCAL_USER", "u-1", "BASIC_ROLE", "role-a", "READ",
                    null, null, null, null, null, null, null, null));
            assertThat(check).isNotNull();
            assertThat(CAPTURED).hasSize(1);
            String body = new String(CAPTURED.get(0).body(), StandardCharsets.UTF_8);
            assertThat(body).contains("\"subjectTypeCode\":\"LOCAL_USER\"");
            // 解码路径：时效字段是 LocalDateTime（ISO-8601、不带偏移），经 Jackson 3 内建时间支持反序列化
            var routes = client.interfaceAdmissionRoutes(new InterfaceAdmissionRoutesReq("reports"));
            assertThat(routes.getData()).isNotNull();
            assertThat(routes.getData().generatedAt()).isEqualTo(LocalDateTime.parse("2026-10-15T08:30:00"));
            assertThat(routes.getData().expiresAt()).isEqualTo(LocalDateTime.parse("2026-10-15T09:30:00"));
            assertThat(routes.getData().routes()).containsExactly(
                new RouteEntry("POST", "/api/reports/export", new AdmissionRequirement("REPORT", "EXPORT")));
            var candidates = client.interfaceAdmissionCandidates(
                new InterfaceAdmissionCandidatesReq("LOCAL_USER", "u-1", "reports"));
            assertThat(candidates.getData()).isNotNull();
            assertThat(candidates.getData().expiresAt()).isEqualTo(LocalDateTime.parse("2026-10-15T09:30:00"));
            assertThat(candidates.getData().operationCandidates()).hasSize(1);
            assertThat(candidates.getData().conditionTimeZone()).isEqualTo("UTC");
            // 路由表与主体无关，请求体只带服务编码
            assertThat(new String(CAPTURED.get(1).body(), StandardCharsets.UTF_8)).isEqualTo("{\"serviceCode\":\"reports\"}");
            assertThat(CAPTURED).hasSize(3);
        });
    }

    /** 契约形态钉死：响应壳 R、两层快照的时效字段名与本地时间线格式与后端序列化一致（防止测试桩与契约漂移）。 */
    @Test
    void snapshotStubsMatchContractShape() throws Exception {
        var mapper = JsonMapper.builder().configureForJackson2().build();
        for (String stub : List.of(ROUTES_JSON, CANDIDATES_JSON)) {
            var data = mapper.readTree(stub).path("data");
            assertThat(data.path("generatedAt").isTextual()).as(stub).isTrue();
            assertThat(data.path("expiresAt").isTextual()).as(stub).isTrue();
            assertThat(data.path("expiresAt").asString()).as(stub)
                .matches("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]+)?$");
        }
    }
}
