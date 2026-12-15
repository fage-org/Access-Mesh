package cn.ac.fage.accessmesh.access;

import cn.ac.fage.accessmesh.access.infrastructure.OAuth2JwtSupport;

import cn.ac.fage.accessmesh.access.support.OAuth2CredentialFixtures;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.PUBLIC_KEYS;
import cn.ac.fage.accessmesh.access.it.OAuth2TestSigningKeys;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.carrying;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.issue;
import static cn.ac.fage.accessmesh.access.it.GatewayTestSignatures.signedByGateway;

import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.CallerType;
import cn.ac.fage.accessmesh.access.user.service.AbstractUserSyncAppService;
import cn.ac.fage.accessmesh.access.domain.service.BizDomainAppService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 安全策略矩阵集成测试（T-ACCESS-004 验收：按公开认证、用户管理、Gateway 权限查询、
 * 外部 sync/full-sync 和权限管理建立可测试的安全策略矩阵）。
 * <p>
 * 全量 Spring Context + 真实安全拦截器链（InternalApiSecret → HeaderSignature →
 * RequestContext），业务 service 层 @MockitoBean（矩阵验证目标为身份层与上下文绑定）。
 * </p>
 * <table>
 *   <tr><th>入口分类</th><th>用例</th><th>期望</th></tr>
 *   <tr><td>公开认证 /api/access/auth/*</td><td>匿名 /api/access/auth/captcha</td><td>200 ANONYMOUS</td></tr>
 *   <tr><td>运维 /actuator/**</td><td>匿名 /actuator/health</td><td>200 ANONYMOUS（G4）</td></tr>
 *   <tr><td>用户管理</td><td>无会话 /user/page</td><td>401 显式门禁（G3）</td></tr>
 *   <tr><td>外部 sync/full-sync</td><td>内部凭证 + sourceService 匹配</td><td>200 SERVICE + serviceCode 绑定（G2）</td></tr>
 *   <tr><td>外部 sync/full-sync</td><td>无内部凭证</td><td>403</td></tr>
 *   <tr><td>权限管理</td><td>内部凭证 + 伪造 X-User-Id 无签名</td><td>403（G1）</td></tr>
 *   <tr><td>权限管理</td><td>内部凭证 + X-User-Id 有效签名</td><td>200 USER（验签才绑定操作者）</td></tr>
 *   <tr><td>权限管理</td><td>内部凭证 + X-User-Id 签给另一条路径的凭证</td><td>403（T-ACCESS-180）</td></tr>
 *   <tr><td>跨请求</td><td>租户串扰</td><td>请求间上下文隔离</td></tr>
 * </table>
 */
@SpringBootTest(
    classes = {AccessServiceApplication.class, AccessServiceApplicationTest.TestDataSourceConfig.class},
    // MOCK：模拟 Servlet Web 环境（不启动真实端口），@AutoConfigureMockMvc 依赖 WebApplicationContext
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
    "JWT_SECRET_KEY=test-jwt-secret-for-security-matrix",
    "ACCESSMESH_SIGNATURE_PUBLIC_KEYS=" + PUBLIC_KEYS,
    // 标准 OAuth2/OIDC 协议面（T-ACCESS-183）：对外地址与 RS256 签名密钥无默认值，未启用 test profile 的上下文须显式提供
    "ACCESS_OAUTH2_PUBLIC_BASE_URL=" + OAuth2TestSigningKeys.PUBLIC_BASE_URL,
    "ACCESS_OAUTH2_SIGNING_ACTIVE_KID=" + OAuth2TestSigningKeys.KID,
    "ACCESS_OAUTH2_SIGNING_KEYS=" + OAuth2TestSigningKeys.SIGNING_KEYS,
    "PERM_INTERNAL_SECRET=test-internal-secret-for-security-matrix"
})
class SecurityMatrixIT {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard tenantAccess;


    private static final String INTERNAL_SECRET = "test-internal-secret-for-security-matrix";
    /** OAuth2 JWT 签发/验签密钥（= 测试属性 JWT_SECRET_KEY，拦截器 @Value 注入同值）。 */
    private static final String JWT_SECRET = "test-jwt-secret-for-security-matrix";

    @Autowired
    private MockMvc mockMvc;

    /** 认证业务层 mock（/auth/captcha 走真实服务会触达 Redis——mock 连接工厂无 connection）。 */
    @MockitoBean
    private cn.ac.fage.accessmesh.access.auth.service.AuthAppService authService;

    /** OAuth2 userinfo 正向链路：mock 用户查询（评审 P1 修复验证）。 */
    @MockitoBean
    private cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService userDomainService;

    /** T-ACCESS-013：OAuth2 JWT 分支客户端启用动态校验依赖（mock 返回启用客户端）。 */
    @MockitoBean
    private cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService oauth2ClientDomainService;

    /** OAuth2 JWT 黑名单检查依赖（底层 mock 连接工厂无 connection，hasKey 默认 false=未撤销）。 */
    @MockitoBean
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;

    /** sync 业务层 mock（矩阵验证目标为身份层放行）。 */
    @MockitoBean
    private AbstractUserSyncAppService abstractUserSyncAppService;

    /** 权限管理业务层 mock（矩阵验证目标为身份层放行）。 */
    @MockitoBean
    private BizDomainAppService bizDomainAppService;

    @MockitoBean
    private cn.ac.fage.accessmesh.access.infrastructure.credential.service.domain.ServiceCredentialDomainService credentials;

    /** 门禁回源业务层 mock（T-ACCESS-167：矩阵验证目标为身份层——内部密钥门禁与匿名上下文绑定）。 */
    @MockitoBean
    private cn.ac.fage.accessmesh.access.tenant.service.TenantGateAppService tenantGateResolver;

    private void stubCredential(long tenantId, String serviceCode) {
        when(credentials.verify("sc-" + serviceCode, "sk-test"))
            .thenReturn(cn.ac.fage.accessmesh.access.infrastructure.credential.service.domain.ServiceCredentialDomainService.VerifyResult.success(
                new cn.ac.fage.accessmesh.access.infrastructure.ServicePrincipal(tenantId, serviceCode, "sc-" + serviceCode)));
    }

    @Test
    @DisplayName("公开认证：/api/access/auth/captcha 匿名可访问（ANONYMOUS 上下文）")
    void authPublicPath_allowsAnonymous() throws Exception {
        mockMvc.perform(post("/api/access/auth/captcha"))
            .andExpect(status().isOk());
        assertThat(AccessRequestContext.getCallerType()).isNull();
    }

    @Test
    @DisplayName("运维：/actuator/** 匿名可访问（G4 修复：不再强制 X-Tenant-Id）")
    void actuatorPath_allowsAnonymous() throws Exception {
        // health 端点组件检查（Redis mock → DOWN → 503）属正常语义；
        // 矩阵验证目标为：匿名不被拦截器拒绝（非 401/403/400）。
        var result = mockMvc.perform(get("/actuator/health")).andReturn();
        assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 400);
    }

    @Test
    @DisplayName("用户管理：持密无用户身份（SERVICE 上下文）→ 403 显式拒绝（G3 门禁保持，T-ACCESS-042 边界收口）")
    void userAdmin_serviceContextWithoutUser_rejected403() throws Exception {
        mockMvc.perform(post("/api/access/user/page")
                // T-ACCESS-042：管理面并入内部密钥边界。无密钥直连由 ServiceAuthArbiter（T-PERM-070 前为 InternalApiSecretInterceptor）
                // 403（transport 边界）；用户面无会话 401 由 Gateway AuthTokenFilter 前置（gateway
                // 模块测试锁定）；本用例锁服务层身份门禁——持密但无用户操作者（SERVICE 上下文）
                // 触达用户态端点必须显式拒绝（旧实现环境性异常 500，已收敛）
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-Tenant-Id", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("评审 P1-1：会话型认证端点 /auth/userinfo 无会话 → 401（不再匿名放行）")
    void authSessionEndpoint_withoutLogin_rejected401() throws Exception {
        mockMvc.perform(post("/api/access/auth/userinfo"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("authorize-preview 同为平台会话端点：无会话 401（2026-10-06 逐任务评审补入矩阵——误配资源规则时 JWT 分支不得覆盖）")
    void authorizePreview_withoutLogin_rejected401() throws Exception {
        mockMvc.perform(post("/api/access/auth/oauth2/authorize-preview")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("T-GW-009：自助改密端点纳入密钥豁免——持密无租户头不被内部凭证分支遮蔽，无会话 401")
    void resetPassword_internalSecretDoesNotShadeSessionBranch_rejected401() throws Exception {
        // 模拟 Gateway 白名单放行形态：InternalSecretFilter 对白名单路径仍无条件注入密钥、
        // HeaderEnrichFilter 不注入 X-Tenant-Id/X-User-Id。旧实现（未入豁免清单）此形态落
        // RequestContextInterceptor 内部凭证纯服务子分支 → 400「缺少必要请求头: X-Tenant-Id」，
        // 到不了会话分支与服务层；豁免后无 INTERNAL_AUTHENTICATED → 会话分支 → 无会话 401。
        mockMvc.perform(post("/api/access/user/reset-password")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":1}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("同步端点安全拒绝完整形态：HTTP 200 + code=200 + data.accepted=false（判别表三件套锁）")
    void syncSecurityDenied_keepsFullHttpEnvelopeShape() throws Exception {
        // T-ACCESS-088 拍板补：三段拼接（服务层断言+静态接线+e2e）升级为 HTTP 层完整形态锁。
        // 凭证身份 example-service vs 载荷 sourceService=svc-mismatch → sourceService 校验拒绝；
        // 若信封包装形态被改动（如改抛 SecurityException→403），本用例变红。
        stubCredential(1L, "example-service");
        mockMvc.perform(post("/api/access/abstract-role/sync")
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-Service-Code", "example-service")
                .header("X-Credential-Id", "sc-example-service")
                .header("X-Credential-Secret", "sk-test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"UPSERT\",\"roleTypeCode\":\"BASIC_ROLE\","
                    + "\"roleExternalId\":\"ext-1\",\"treeRootExternalId\":\"root-1\","
                    + "\"sourceService\":\"svc-mismatch\","
                    + "\"syncVersion\":{\"occurredAt\":\"2026-01-01T00:00:00\",\"sequenceNo\":1}}"))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(200))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.accepted").value(false));
    }

    @Test
    @DisplayName("T-GW-009：豁免不反向加宽——非豁免 user 端点无密钥仍 403（user 族豁免仅 reset-password）")
    void userEndpoint_notExempt_withoutSecret_rejected403() throws Exception {
        // 反向退化锁（claude 外评处置补强）：若豁免被加宽为 /api/access/user/** 整族，
        // /user/page 无密钥将落会话分支 401 而非本断言的 403——密钥 transport 边界
        // （「仅经 Gateway 或持密服务可达」）对全部非豁免 /api/access/** 端点保持。
        mockMvc.perform(post("/api/access/user/page")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("评审 P3：精确路径 /actuator 匿名放行（公开契约一致）")
    void actuatorRootPath_allowsAnonymous() throws Exception {
        var result = mockMvc.perform(get("/actuator")).andReturn();
        assertThat(result.getResponse().getStatus()).isNotIn(401, 403, 400);
    }

    @Test
    @DisplayName("评审 P1：OAuth2 签发 JWT → /auth/oauth2/userinfo 200（正向链路修复验证）")
    void oauth2Userinfo_withIssuedJwt_allowed() throws Exception {
        // T-ACCESS-013：客户端启用动态校验（mock 返回启用客户端）
        cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client client =
            new cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client();
        client.setClientId("admin-web");
        client.setStatus(1);
        client.setTenantId(1L);
        when(oauth2ClientDomainService.findActiveByClientId(1L, "admin-web")).thenReturn(client);

        // 模拟 OAuth2 签发链路（OAuth2JwtSupport.createToken，loginType=oauth2、jwt-secret-key）
        long ts = System.currentTimeMillis() / 1000;
        String jwt = cn.ac.fage.accessmesh.access.infrastructure.OAuth2JwtSupport.createToken("oauth2", 100L, "oauth2", 3600,
            OAuth2CredentialFixtures.claims(java.util.Map.of("tenant_id", "1", "jti", "jti-it-" + ts, "client_id", "admin-web")), JWT_SECRET);
        cn.ac.fage.accessmesh.access.user.entity.SysUser user = new cn.ac.fage.accessmesh.access.user.entity.SysUser();
        user.setId(100L);
        user.setTenantId(1L);
        user.setUsername("oauth2-user");
        user.setPassword(OAuth2CredentialFixtures.PASSWORD_HASH);
        user.setStatus(1);
        when(userDomainService.selectValidById(1L, 100L)).thenReturn(user);
        when(userDomainService.isActive(user)).thenReturn(true);

        mockMvc.perform(post("/api/access/auth/oauth2/userinfo")
                .header("Authorization", "Bearer " + jwt))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                .jsonPath("$.data.sub").value("100"));
        // afterCompletion 清理（防泄漏断言）
        assertThat(AccessRequestContext.get()).isNull();
    }

    @Test
    @DisplayName("T-ACCESS-013：客户端禁用 → userinfo 401（动态启用校验，禁用立即失效）")
    void oauth2Userinfo_withDisabledClient_rejected401() throws Exception {
        when(oauth2ClientDomainService.findActiveByClientId(1L, "admin-web")).thenReturn(null);
        when(stringRedisTemplate.hasKey(org.mockito.ArgumentMatchers.anyString())).thenReturn(false);
        long ts = System.currentTimeMillis() / 1000;
        String jwt = cn.ac.fage.accessmesh.access.infrastructure.OAuth2JwtSupport.createToken("oauth2", 100L, "oauth2", 3600,
            java.util.Map.of("tenant_id", "1", "jti", "jti-disabled-" + ts, "client_id", "admin-web"), JWT_SECRET);

        mockMvc.perform(post("/api/access/auth/oauth2/userinfo")
                .header("Authorization", "Bearer " + jwt))
            .andExpect(status().isUnauthorized());
    }

    // 注：非开放路径带有效 JWT → 401（默认拒绝）由 RequestContextInterceptorTest
    // shouldReject_whenOAuth2JwtOnNonOAuth2Path 覆盖（mockStatic StpUtil）。
    // 本 IT 的 mock 环境（无 Sa-Token filter 链）下带 Authorization 头调用 StpUtil.isLogin()
    // 会因 SaTokenContextException（IllegalArgumentException 子类）被 advice 转 400，
    // 无法真实表达会话分支语义，故不在 IT 重复该矩阵。

    // 评审 P1-1（/error ERROR dispatch 不 401 掩蔽）由 RequestContextInterceptorTest 单测覆盖
    // （MockHttpServletRequest.setDispatcherType(ERROR) 直接验证拦截器分支）

    @Test
    @DisplayName("外部 sync：服务凭证（身份由凭证行派生，sourceService 须与之一致）→ 身份层放行（G2）")
    void sync_withServiceCredential_bindsServiceContext() throws Exception {
        stubCredential(1L, "example-service");

        mockMvc.perform(post("/api/access/abstract-user/sync")
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-Service-Code", "example-service")
                .header("X-Credential-Id", "sc-example-service")
                .header("X-Credential-Secret", "sk-test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"UPSERT\",\"subjectTypeCode\":\"USER\","
                    + "\"subjectExternalId\":\"u1\",\"name\":\"U1\",\"enabled\":true,"
                    + "\"sourceService\":\"example-service\",\"sourceEntityType\":\"user\","
                    + "\"sourceEntityId\":\"u1\","
                    + "\"syncVersion\":{\"occurredAt\":\"2026-01-01T00:00:00\",\"sequenceNo\":1}}"))
            .andExpect(status().isOk());
        // afterCompletion 已清理：此断言为泄漏检测；SERVICE 上下文绑定与 serviceCode 语义
        // 由 RequestContextInterceptorTest 单元覆盖（职责划分）
        assertThat(AccessRequestContext.get()).isNull();
    }

    @Test
    @DisplayName("外部 sync：无内部凭证 → 403（服务身份认证强制）")
    void sync_withoutInternalSecret_rejected403() throws Exception {
        mockMvc.perform(post("/api/access/abstract-user/sync")
                .header("X-Tenant-Id", "1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("T-ACCESS-167：门禁回源端点只认内部密钥——无密钥/错密钥/持密带未签名用户头 403；持密纯服务调用放行并绑定匿名上下文")
    void tenantGateResolve_acceptsOnlyPlainInternalServiceCalls() throws Exception {
        String path = "/internal/tenant-gate/resolve";
        String body = "{\"tenantId\":1}";
        mockMvc.perform(post(path).header("X-Tenant-Id", "1")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        mockMvc.perform(post(path).header("X-Internal-Secret", "wrong-secret")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        // 内部密钥不豁免用户头验签（G1）：回源是纯服务调用，不得顺带绑定用户身份
        mockMvc.perform(post(path).header("X-Internal-Secret", INTERNAL_SECRET).header("X-User-Id", "999")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(tenantGateResolver);

        var bound = new java.util.ArrayList<cn.ac.fage.accessmesh.access.infrastructure.RequestContext>();
        when(tenantGateResolver.resolve(1L)).thenAnswer(invocation -> {
            bound.add(AccessRequestContext.get());
            return new cn.ac.fage.accessmesh.common.security.TenantGateResolveResp(1L, "ENABLED", 1, 1);
        });
        mockMvc.perform(post(path).header("X-Internal-Secret", INTERNAL_SECRET)
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value(200))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.status").value("ENABLED"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.gateRevision").value(1));
        assertThat(bound).singleElement().satisfies(context -> {
            assertThat(context.callerType()).isEqualTo(CallerType.ANONYMOUS);
            assertThat(context.tenantId()).isNull();
            assertThat(context.operatorId()).isNull();
        });
    }

    @Test
    @DisplayName("权限管理：内部凭证 + 伪造 X-User-Id 无签名 → 403（G1：验签才绑定操作者）")
    void permManage_withInternalSecretAndForgedUserId_rejected403() throws Exception {
        mockMvc.perform(post("/api/access/biz-domain/list")
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-User-Id", "999")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isForbidden());
        assertThat(AccessRequestContext.get()).isNull();
    }

    @Test
    @DisplayName("权限管理：内部凭证 + X-User-Id 有效签名 → 身份层放行（验签才绑定操作者）")
    void permManage_withInternalSecretAndVerifiedUserId_allowed() throws Exception {
        mockMvc.perform(post("/api/access/biz-domain/list")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .with(signedByGateway("100", "1"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isOk());
        // 上下文绑定语义（验签才绑定操作者）由 RequestContextInterceptorTest 单元覆盖；
        // perform 返回后 afterCompletion 已清理
        assertThat(AccessRequestContext.get()).isNull();
    }

    @Test
    @DisplayName("权限管理：内部凭证 + X-User-Id 签给另一条路径的凭证 → 403（凭证绑定路径，T-ACCESS-180）")
    void permManage_withInternalSecretAndCredentialForAnotherPath_rejected403() throws Exception {
        // 凭证签给用户分页端点，拿到业务域列表端点重放
        mockMvc.perform(post("/api/access/biz-domain/list")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .with(carrying("100", "1", issue("100", "1", "POST", "/api/access/user/page")))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isForbidden());
        assertThat(AccessRequestContext.get()).isNull();
    }

    @Test
    @DisplayName("跨请求隔离：前一请求 afterCompletion 清理后，后一请求绑定自己的租户（防租户串扰）")
    void requestIsolation_preventsTenantCrosstalk() throws Exception {
        stubCredential(1L, "svc-a");
        stubCredential(2L, "svc-b");

        // 请求 A：租户 1（SERVICE 上下文）
        mockMvc.perform(post("/api/access/abstract-user/sync")
                .header("X-Tenant-Id", "1")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-Service-Code", "svc-a")
                .header("X-Credential-Id", "sc-svc-a")
                .header("X-Credential-Secret", "sk-test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"UPSERT\",\"subjectTypeCode\":\"USER\","
                    + "\"subjectExternalId\":\"u1\",\"name\":\"U1\",\"enabled\":true,"
                    + "\"sourceService\":\"svc-a\",\"sourceEntityType\":\"user\","
                    + "\"sourceEntityId\":\"u1\","
                    + "\"syncVersion\":{\"occurredAt\":\"2026-01-01T00:00:00\",\"sequenceNo\":1}}"))
            .andExpect(status().isOk());
        // afterCompletion 已清理：同一线程上下文不得残留租户 1（防租户串扰的关键断言）
        assertThat(AccessRequestContext.getTenantId()).isNull();

        // 请求 B：租户 2（SERVICE 上下文）
        mockMvc.perform(post("/api/access/abstract-user/sync")
                .header("X-Tenant-Id", "2")
                .header("X-Internal-Secret", INTERNAL_SECRET)
                .header("X-Service-Code", "svc-b")
                .header("X-Credential-Id", "sc-svc-b")
                .header("X-Credential-Secret", "sk-test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"operation\":\"UPSERT\",\"subjectTypeCode\":\"USER\","
                    + "\"subjectExternalId\":\"u1\",\"name\":\"U1\",\"enabled\":true,"
                    + "\"sourceService\":\"svc-b\",\"sourceEntityType\":\"user\","
                    + "\"sourceEntityId\":\"u1\","
                    + "\"syncVersion\":{\"occurredAt\":\"2026-01-01T00:00:00\",\"sequenceNo\":1}}"))
            .andExpect(status().isOk());
        // 请求 B 后上下文同样已清理（两次请求间无残留）
        assertThat(AccessRequestContext.get()).isNull();
    }

}
