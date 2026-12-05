package cn.ac.fage.accessmesh.access;

import cn.ac.fage.accessmesh.access.AccessServiceApplication;
import cn.ac.fage.accessmesh.access.AccessServiceApplicationTest;
import cn.ac.fage.accessmesh.access.resource.dto.req.ServiceConfigSyncV2Req;
import cn.ac.fage.accessmesh.access.resource.dto.resp.ServiceConfigSyncResp;
import cn.ac.fage.accessmesh.access.resource.service.ServiceSyncAppService;
import cn.ac.fage.accessmesh.common.enums.GlobalErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ApiItem.operationCode 字段退役的运行时回归锁（T-PERM-053，2026-09-05）。
 * <p>
 * 该字段既不落库（resource_api_mapping 无对应列）也不参与鉴权（运行时固定
 * API:ACCESS），删除属契约修正。全局 ObjectMapper 来自 common
 * {@code CacheAutoConfiguration#cacheObjectMapper()}（裸 new，FAIL_ON_UNKNOWN_PROPERTIES
 * 未关闭，@ConditionalOnMissingBean 顶掉 Boot 宽容默认）——仍携带该字段的旧请求体
 * 在反序列化层即被拒绝。本测试经完整请求链（真实拦截器 + 上下文 mapper）锁定：
 * 新载荷（无 operationCode）反序列化成功并全量到达业务层；旧载荷（含 operationCode）
 * 400 且不触达业务层。若未来 mapper 配置漂移为宽容模式（旧载荷静默 200），本锁失败
 * ——契约反向依赖严格 mapper，漂移须经由本测试显式重审。
 * </p>
 * <p>
 * 两用例在旧实现（字段仍存在且 @NotBlank）下均失败：新载荷缺字段被 @Valid 拒 400、
 * 旧载荷携字段反序列化通过达业务层 200——锁与字段删除语义同向。
 * </p>
 */
@SpringBootTest(
    classes = {AccessServiceApplication.class, AccessServiceApplicationTest.TestDataSourceConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.MOCK
)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    // H2 内存库无 Flyway 支持模块（V1 为 PostgreSQL 专用 DDL）：上下文装配轨关闭应用启动自动迁移
    "spring.flyway.enabled=false",
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "spring.autoconfigure.exclude=org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration,org.redisson.spring.starter.RedissonAutoConfigurationV4,com.alibaba.cloud.nacos.NacosConfigAutoConfiguration,com.alibaba.cloud.nacos.NacosDiscoveryAutoConfiguration,com.alibaba.cloud.nacos.discovery.NacosDiscoveryClientConfiguration",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "JWT_SECRET_KEY=test-jwt-secret-for-sync-operation-code-retired",
    "ACCESSMESH_SIGNATURE_SECRET=test-signature-secret-for-sync-operation-code-retired",
    "PERM_INTERNAL_SECRET=test-internal-secret-for-sync-operation-code-retired"
})
class ServiceConfigSyncOperationCodeRetiredTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard tenantAccess;


    private static final String INTERNAL_SECRET = "test-internal-secret-for-sync-operation-code-retired";

    private static org.springframework.http.HttpHeaders signedUserHeaders() throws Exception {
        long timestamp = System.currentTimeMillis() / 1000;
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec("test-signature-secret-for-sync-operation-code-retired"
            .getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = java.util.HexFormat.of().formatHex(mac.doFinal(("100|1|" + timestamp)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var headers = new org.springframework.http.HttpHeaders();
        headers.add("X-User-Id", "100");
        headers.add("X-User-Signature", signature);
        headers.add("X-Signature-Timestamp", String.valueOf(timestamp));
        return headers;
    }

    /** 唯一活跃调用方为管理前端服务接口配置页；此处以 SERVICE 凭证身份直达端点（业务层 mock）。 */
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ServiceSyncAppService serviceSyncAppService;

    @Test
    @DisplayName("锁步后载荷：不含 operationCode 反序列化成功，其余字段全量到达业务层")
    void sync_withoutOperationCode_accepted() throws Exception {
        when(serviceSyncAppService.syncInterfacesV2(eq(1L), org.mockito.ArgumentMatchers.any(ServiceConfigSyncV2Req.class)))
            .thenReturn(new ServiceConfigSyncResp(1, 0, 1, 0, 0, 0));
        String body = """
            {
              "serviceCode": "my-svc",
              "syncMode": "FULL",
              "groups": [
                {
                  "groupCode": "default",
                  "groupName": "默认",
                  "apis": [
                    {
                      "name": "查询列表",
                      "httpMethod": "POST",
                      "path": "/api/demo/list",
                      "resourceCode": "my-svc:demo:list",
                      "description": "示例",
                      "requiredPermission": {"resourceTypeCode":"REPORT","operationCode":"VIEW"}
                    }
                  ]
                }
              ]
            }
            """;
        mockMvc.perform(post("/api/access/service-config/sync-v2")
                .headers(signedUserHeaders())
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value(200))
            .andExpect(jsonPath("$.data.createdMappings").value(1));

        ArgumentCaptor<ServiceConfigSyncV2Req> captor = ArgumentCaptor.forClass(ServiceConfigSyncV2Req.class);
        verify(serviceSyncAppService).syncInterfacesV2(eq(1L), captor.capture());
        ServiceConfigSyncV2Req.ApiItem api = captor.getValue().groups().get(0).apis().get(0);
        assertThat(api.name()).isEqualTo("查询列表");
        assertThat(api.httpMethod()).isEqualTo("POST");
        assertThat(api.path()).isEqualTo("/api/demo/list");
        assertThat(api.resourceCode()).isEqualTo("my-svc:demo:list");
        assertThat(api.description()).isEqualTo("示例");
    }

    @Test
    @DisplayName("旧载荷仍含 operationCode → 400（严格 mapper 未知字段拒绝），不触达业务层")
    void sync_withLegacyOperationCode_rejected400() throws Exception {
        String body = """
            {
              "serviceCode": "my-svc",
              "syncMode": "FULL",
              "groups": [
                {
                  "groupCode": "default",
                  "groupName": "默认",
                  "apis": [
                    {
                      "name": "查询列表",
                      "httpMethod": "POST",
                      "path": "/api/demo/list",
                      "operationCode": "ACCESS",
                      "resourceCode": "my-svc:demo:list",
                      "description": "示例"
                    }
                  ]
                }
              ]
            }
            """;
        mockMvc.perform(post("/api/access/service-config/sync-v2")
                .headers(signedUserHeaders())
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            // 信封码断言锁定 400 + 90001 形态（HttpMessageNotReadable 通道；负向载荷
            // 与正向同构仅多一个未知字段、@NotBlank 全提供不触发 @Valid，400 只能来自
            // 反序列化拒绝——90001 与 MethodArgumentNotValidException 同码，信封码自身
            // 不分辨通道；通道组合由正向用例经同一请求链到达业务层补证）
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value(GlobalErrorCode.VALIDATION_FAILED.code()));

        verifyNoInteractions(serviceSyncAppService);
    }
}
