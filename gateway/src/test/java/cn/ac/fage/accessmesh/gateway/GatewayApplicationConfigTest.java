package cn.ac.fage.accessmesh.gateway;

import cn.ac.fage.accessmesh.gateway.cache.PermInvalidationSubscriber;
import cn.ac.fage.accessmesh.gateway.filter.HeaderCleanFilter;
import cn.ac.fage.accessmesh.gateway.filter.PathNormalizationFilter;
import cn.ac.fage.accessmesh.gateway.filter.SignatureEnrichFilter;
import cn.ac.fage.accessmesh.gateway.support.TestSigningKeys;
import org.springframework.cloud.gateway.filter.headers.HttpHeadersFilter;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import java.net.InetSocketAddress;
import reactor.core.publisher.Mono;
import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.web.cors.CorsConfiguration;
import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.cloud.gateway.route.RouteDefinitionLocator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.ReactiveRedisConnectionFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.test.context.TestPropertySource;
import org.slf4j.LoggerFactory;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.layout.JsonLayout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Gateway 配置加载上下文测试（T-ACCESS-003 评审 P1 修复，2026-08-14）。
 * <p>
 * 背景：Boot 3 / Spring Cloud 2023 默认不加载 bootstrap.yml（无 spring-cloud-starter-bootstrap、
 * 无 bootstrap.enabled=true），原 gateway 配置（sa-token/Redis/路由/Nacos）实际全部失效——
 * Gateway 用默认 token-name=satoken 读不到 access-service 写入的 Authorization:login:* 会话。
 * 本任务将 bootstrap.yml 迁移为 application.yml（Boot 3 标准 ConfigData + spring.config.import）。
 * 本测试证明：迁移后 sa-token 权威值、Redis DB 0、路由定义与 gateway.* 自定义配置确实加载。
 * </p>
 */
@SpringBootTest(
    classes = {GatewayApplication.class, GatewayApplicationConfigTest.TestInfraConfig.class},
    // MOCK：保留 reactive Web 上下文（WebFlux），ServerProperties 等 Web 自动配置生效
    // （Spring Cloud Gateway 的 NettyConfiguration 依赖 ServerProperties；NONE 下不加载导致启动失败）
    webEnvironment = SpringBootTest.WebEnvironment.MOCK
)
@TestPropertySource(properties = {
    // Nacos ConfigData 隔离：覆盖 application.yml 的 nacos import，测试不连接 Nacos
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    // T-ACCESS-021 防回归护栏（保留）：access-service test 依赖曾把 webmvc 带入测试类路径，
    // Boot 默认推导翻成 SERVLET（触发 Gateway MvcFoundOnClasspathException、路由自动配置
    // 整体失效）；T-ACCESS-031 该依赖迁出 e2e 模块后类路径已无 webmvc，显式 reactive
    // 声明防御性钉住语义
    "spring.main.web-application-type=reactive",
    // 排除 Redis/Nacos 自动配置（基础设施由 TestInfraConfig 提供）；Redisson /
    // sa-token servlet 版 / DataSource 族为 T-ACCESS-021 随 access-service test 依赖
    // 引入的排除，T-ACCESS-031 依赖迁出后类路径已无对应触发类（no-op 护栏，留作
    // 防回归——依赖树再漂移引入同类自动配置仍被挡住）；RedissonCacheAutoConfiguration
    // 类本身随 common 常在，仅 Redisson 类存在时激活，排除持续有效
    "spring.autoconfigure.exclude=org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration,org.springframework.boot.data.redis.autoconfigure.DataRedisRepositoriesAutoConfiguration,org.springframework.boot.data.redis.autoconfigure.DataRedisReactiveAutoConfiguration,com.alibaba.cloud.nacos.NacosConfigAutoConfiguration,com.alibaba.cloud.nacos.NacosDiscoveryAutoConfiguration,com.alibaba.cloud.nacos.discovery.NacosDiscoveryClientConfiguration,org.redisson.spring.starter.RedissonAutoConfigurationV4,cn.ac.fage.accessmesh.common.cache.RedissonCacheAutoConfiguration,cn.dev33.satoken.spring.SaTokenContextRegister,org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration",
    "logging.level.cn.ac.fage.accessmesh=WARN",
    "PERM_INTERNAL_SECRET=test-internal-secret-for-gateway-test"
})
class GatewayApplicationConfigTest {

    /** T-ACCESS-180：签名私钥运行期生成，经动态属性注入（application.yml 的占位符从环境解析）。 */
    private static final TestSigningKeys SIGNING_KEYS = TestSigningKeys.generate();

    @DynamicPropertySource
    static void gatewaySigningKey(DynamicPropertyRegistry registry) {
        registry.add("ACCESSMESH_SIGNATURE_ACTIVE_KID", () -> SIGNING_KEYS.keyId);
        registry.add("ACCESSMESH_SIGNATURE_PRIVATE_KEY", SIGNING_KEYS::privateKey);
    }

    @Autowired
    private ApplicationContext applicationContext;
    @MockitoBean
    private org.springframework.data.redis.core.ReactiveStringRedisTemplate tenantGateRedis;

    /**
     * Mock 权限失效订阅器：SmartLifecycle start() 在上下文刷新时执行 Redis pub/sub 订阅，
     * 测试环境不连真实 Redis，替换为 mock 避免订阅逻辑在测试上下文执行。
     */
    @MockitoBean
    private PermInvalidationSubscriber permInvalidationSubscriber;

    /**
     * 测试基础设施：mock Redis 连接工厂，满足 sa-token-redis-jackson 自动配置
     * （saTokenRedisTemplate 创建）与 SaTokenConfig.saTokenDao 的依赖。
     */
    @TestConfiguration
    static class TestInfraConfig {

        @Bean
        RedisConnectionFactory redisConnectionFactory() {
            return Mockito.mock(RedisConnectionFactory.class);
        }

        @Bean
        ReactiveRedisConnectionFactory reactiveRedisConnectionFactory() {
            return Mockito.mock(ReactiveRedisConnectionFactory.class);
        }
    }

    @Test
    @DisplayName("迁移后配置加载成功，Sa-Token 权威值与 access-service 一致")
    void saTokenConfigMatchesAuthority() {
        // application.yml（原 bootstrap.yml）迁移后 sa-token 块必须真正加载：
        // 未加载时 SaManager.getConfig() 为默认值（token-name=satoken、timeout=86400、token-style=uuid 默认空）
        SaTokenConfig config = SaManager.getConfig();
        assertTrue("Authorization".equals(config.getTokenName()),
            "token-name 必须为 Authorization（未加载时默认 satoken），实际 " + config.getTokenName());
        assertTrue("Bearer".equals(config.getTokenPrefix()),
            "token-prefix 必须为 Bearer，实际 " + config.getTokenPrefix());
        assertTrue("uuid".equals(config.getTokenStyle()),
            "token-style 必须为 uuid，实际 " + config.getTokenStyle());
        assertTrue(7200 == config.getTimeout(),
            "timeout 必须为 7200（2 小时），实际 " + config.getTimeout());
        assertTrue(1800 == config.getActiveTimeout(),
            "active-timeout 必须为 1800（30 分钟滑动续期），实际 " + config.getActiveTimeout());
        assertTrue(config.getIsConcurrent(), "is-concurrent 必须为 true");
        assertTrue(!config.getIsShare(), "is-share 必须为 false");
        // 令牌仅经 Authorization 头传递：sa-token 默认 isReadCookie=true，若 yml 未显式
        // 关闭则回退默认值即重开 Cookie 承载通道（CSRF 面，双端与 AuthTokenFilter 同步关闭）
        assertTrue(!config.getIsReadCookie(), "is-read-cookie 必须为 false（Cookie 承载通道已关闭），实际 " + config.getIsReadCookie());
        // is-log 权威值锚定（2026-10-06 逐任务评审补）：九个共键中唯一无权威断言的键——
        // 双端同值翻转（如误开 is-log=true）原不可检出；sa-token 默认 false，锚定 false
        assertTrue(!config.getIsLog(), "is-log 必须为 false（生产不打印鉴权日志；误开为敏感面），实际 " + config.getIsLog());
    }

    @Test
    @DisplayName("Redis 配置加载：database=0（与 access-service 共享会话键命名空间的前提）")
    void redisConfigLoadsDatabaseZero() {
        String db = applicationContext.getEnvironment().getProperty("spring.data.redis.database");
        assertTrue("0".equals(db), "Redis database 必须为 0（与 access-service 共享会话存储），实际 " + db);
    }

    @Test
    void forwardedClientIpSurvivesActualOutboundHeaderFilters() {
        var request = MockServerHttpRequest
            .post("http://localhost/api/access/auth/userinfo")
            .remoteAddress(new InetSocketAddress("10.0.0.99", 12345))
            .header("X-Forwarded-For", "203.0.113.7", "192.0.2.9")
            .header("X-Forwarded-Host", "untrusted.example")
            .header("Forwarded", "for=203.0.113.7").build();
        var exchange = MockServerWebExchange.from(request);
        var filters = applicationContext.getBeanProvider(
            HttpHeadersFilter.class).orderedStream().toList();
        applicationContext.getBean(HeaderCleanFilter.class)
            .filter(exchange, cleaned -> {
                var forwarded = HttpHeadersFilter.filterRequest(filters, cleaned);
                assertThat(forwarded.get("X-Forwarded-For")).containsExactly("10.0.0.99");
                assertThat(forwarded.getFirst("X-Forwarded-Host")).isNull();
                assertThat(forwarded.getFirst("Forwarded")).isNull();
                return Mono.empty();
            }).block();

        var noPeer = MockServerWebExchange.from(
            MockServerHttpRequest.post("http://localhost/api/access/auth/userinfo")
                .header("X-Forwarded-For", "203.0.113.7").build());
        var forwarded = HttpHeadersFilter.filterRequest(filters, noPeer);
        assertThat(forwarded.getFirst("X-Forwarded-For")).isNull();
    }

    /**
     * T-ACCESS-003 第三轮评审 P2 修复（2026-08-14）：日志实现回归校验。
     * 若 spring-boot-starter-logging（Logback）再次进入 classpath（与 log4j2 双 Provider 并存时
     * SLF4J 实际选择 Logback），log4j2-spring.xml 配置会被忽略——此断言确保 SLF4J 绑定 Log4j2。
     */
    @Test
    @DisplayName("日志实现为 Log4j2（log4j2-spring.xml 生效的前提，防 Logback 回归）")
    void loggingImplementationIsLog4j2() {
        org.slf4j.ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        assertTrue(factory instanceof org.apache.logging.slf4j.Log4jLoggerFactory,
            "SLF4J 必须绑定 Log4j2（若为 Logback 则 log4j2-spring.xml 被忽略），实际 " + factory.getClass().getName());
        // Logback 已从依赖树排除（pom 排除 spring-boot-starter-logging），其类不在 classpath，无需反向断言
    }

    /**
     * T-ACCESS-003 第四轮评审 P2 修复（2026-08-14）：配置解析与布局回归校验。
     * 原配置将 Property 直接放根节点（Log4j2 报 Unknown object Property 后忽略），
     * ${LOG_PATTERN} 输出为字面量导致日志内容丢失——该错误不阻断启动、仅靠 Provider
     * 测试无法捕获。此断言校验实际 Appender 存在且 Layout 为 JsonLayout
     * （project-rules §4.2 全环境 JSON）：配置错误或布局回退（PatternLayout）时失败。
     */
    @Test
    @DisplayName("Log4j2 配置成功解析且 Layout 为 JSON（防 Property 字面量/布局回归）")
    void log4j2ConfigParsesWithJsonLayout() {
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        Configuration cfg = ctx.getConfiguration();
        Appender console = cfg.getRootLogger().getAppenders().get("Console");
        assertNotNull(console,
            "Console Appender 必须存在（log4j2-spring.xml 配置解析失败时 Appenders 为空）");
        assertTrue(console.getLayout() instanceof JsonLayout,
            "Layout 必须为 JsonLayout（project-rules §4.2），实际 " + console.getLayout().getClass().getName());
    }

    @Test
    @DisplayName("路由契约：恰为 access-service/example-service 2 条，单命名空间无 StripPrefix（T-ACCESS-042）")
    void routesAreDefined() {
        RouteDefinitionLocator locator = applicationContext.getBean(RouteDefinitionLocator.class);
        assertNotNull(locator, "RouteDefinitionLocator 必须存在");
        var routes = locator.getRouteDefinitions().collectList().block();
        assertNotNull(routes, "路由定义必须可加载");
        // T-ACCESS-042：URL 单命名空间——外部路径=服务路径 /api/<服务命名空间>/**，
        // 按第二段路由、无 StripPrefix；/admin、/perm 外部前缀与 auth-routes 直通路由退役
        var byId = new java.util.HashSet<String>();
        var byUri = new java.util.HashSet<String>();
        routes.forEach(r -> {
            byId.add(r.getId());
            byUri.add(r.getUri().toString());
        });
        // 路由定义总数直接断言（byId 是 Set，重复 ID 的额外路由会被折叠，Set 大小证明不了定义数）
        assertTrue(routes.size() == 2, "路由定义总数必须恰为 2（access-service/example-service，防增删路由静默漂移），实际 " + routes.size());
        assertTrue(byId.size() == 2, "路由 ID 不得重复（重复 ID 的多条定义会被 Set 折叠），实际不同 ID " + byId);
        assertTrue(byId.contains("access-service"), "必须存在路由 access-service，实际 " + byId);
        assertTrue(byId.contains("example-service"), "必须存在路由 example-service，实际 " + byId);
        assertTrue(!byId.contains("auth-routes"), "auth-routes 直通路由必须删除（/api/access/auth/** 并入统一路由），实际 " + byId);
        assertTrue(byUri.contains("lb://access-service"), "发现目标必须包含 lb://access-service，实际 " + byUri);
        routes.stream().filter(r -> "access-service".equals(r.getId())).findFirst().ifPresent(r -> {
            assertTrue(r.getUri().toString().equals("lb://access-service"),
                "access-service 路由目标必须为 lb://access-service，实际 " + r.getUri());
            assertTrue(r.getPredicates().stream()
                    .anyMatch(p -> "Path".equals(p.getName())
                        && p.getArgs().containsValue("/api/access/**")),
                "access-service 路由必须覆盖 /api/access/**（单命名空间），实际 " + r.getPredicates());
            assertTrue(r.getFilters().stream()
                    .noneMatch(f -> "StripPrefix".equals(f.getName())),
                "单命名空间外部路径=服务路径，不得存在 StripPrefix（T-ACCESS-042 退役），实际 " + r.getFilters());
            assertTrue("access-service".equals(r.getMetadata().get("serviceCode")),
                "access-service 路由 metadata.serviceCode 必须为 access-service，实际 " + r.getMetadata().get("serviceCode"));
        });
        routes.stream().filter(r -> "example-service".equals(r.getId())).findFirst().ifPresent(r -> {
            assertTrue(r.getPredicates().stream()
                    .anyMatch(p -> "Path".equals(p.getName()) && p.getArgs().containsValue("/api/example/**")),
                "example-service 必须覆盖 /api/example/**（外部=服务路径），实际 " + r.getPredicates());
            assertTrue(r.getFilters().stream()
                    .noneMatch(f -> "StripPrefix".equals(f.getName())),
                "example-service 同规则无 StripPrefix，实际 " + r.getFilters());
        });
        // T-ACCESS-167：门禁回源端点只供网关服务间直连调用，任何路由谓词都不得匹配它（/internal/** 不对外暴露）
        var pathPatterns = routes.stream().flatMap(r -> r.getPredicates().stream())
            .filter(p -> "Path".equals(p.getName()))
            .flatMap(p -> p.getArgs().values().stream().map(String::valueOf)).toList();
        assertTrue(pathPatterns.stream().noneMatch(pattern ->
                new org.springframework.util.AntPathMatcher().match(pattern,
                    cn.ac.fage.accessmesh.common.security.TenantGateProtocol.RESOLVE_PATH)),
            "门禁回源端点不得被任何网关路由覆盖，实际 Path 谓词 " + pathPatterns);
        assertTrue(byUri.stream().noneMatch(u -> u.contains("admin-service") || u.contains("permission-center")),
            "路由发现目标不得残留旧服务名，实际 " + byUri);
        assertTrue(byId.stream().noneMatch(id -> id.equals("admin-service") || id.equals("permission-center")),
            "路由 id 不得残留旧服务名，实际 " + byId);
    }

    @Test
    @DisplayName("gateway.* 自定义配置加载：permission.service-url 与 whitelist")
    void gatewayCustomPropertiesLoad() {
        GatewayProperties props = applicationContext.getBean(GatewayProperties.class);
        assertNotNull(props, "GatewayProperties 必须存在");
        assertTrue("lb://access-service".equals(props.getPermission().getServiceUrl()),
            "permission.service-url 必须为 lb://access-service（T-ACCESS-010 切换），实际 " + props.getPermission().getServiceUrl());
        // T-ACCESS-042（外评 P2 收窄）：会话入口族精确清单——整族 /api/access/auth/** 放行会罩住
        // 运行时鉴权端点（旧形态它们不匹配 /auth/**，非等价替换）；清单与 SecurityWebMvcConfig
        // 密钥豁免同源
        var wl = props.getWhitelist().getPaths();
        for (String p : java.util.List.of("/api/access/auth/captcha", "/api/access/auth/login",
                "/api/access/auth/browser-login", "/api/access/auth/browser-logout",
                "/api/access/auth/logout", "/api/access/auth/userinfo",
                "/api/access/auth/user-menu", "/api/access/auth/oauth2/**",
                // T-GW-009：自助改密通道（forceResetPwd 阻断人群经 Gateway 必达，回归锁=本断言在
                // 未纳入白名单的旧实现下失败；服务层 Sa-Token 登录校验兜底不变）
                "/api/access/user/reset-password")) {
            assertTrue(wl.contains(p), "whitelist 必须包含会话入口端点 " + p + "，实际 " + wl);
        }
        assertTrue(!wl.contains("/api/access/auth/**"),
            "whitelist 不得整族放行 /api/access/auth/**（运行时鉴权端点须走会话/权限校验），实际 " + wl);
        assertTrue(!wl.contains("/auth/**"),
            "whitelist 不得残留旧形态 /auth/**（auth 家族已并入 /api/access/auth/**），实际 " + wl);
        org.springframework.util.AntPathMatcher m = new org.springframework.util.AntPathMatcher();
        // 运行时鉴权端点（T-ACCESS-062 后：check/batch-check/query-resources/query-scopes；
        // T-ACCESS-181：操作准入三端点 interface-admission 与两层快照 routes/candidates），
        // 与 SecurityWebMvcConfig 密钥豁免口径同源
        for (String runtime : java.util.List.of("/api/access/auth/check", "/api/access/auth/batch-check",
                "/api/access/auth/query-resources", "/api/access/auth/query-scopes",
                "/api/access/auth/interface-admission", "/api/access/auth/interface-admission-routes",
                "/api/access/auth/interface-admission-candidates")) {
            assertTrue(wl.stream().noneMatch(pat -> m.match(pat, runtime)),
                "whitelist 不得放行运行时鉴权端点 " + runtime + "，实际 " + wl);
        }
        // T-GW-007：主端口白名单不得含任何 /actuator 路径（actuator 经独立管理端口提供）
        assertTrue(props.getWhitelist().getPaths().stream().noneMatch(p -> p.startsWith("/actuator")),
            "whitelist 不得包含 /actuator/**（T-GW-007 移至管理端口），实际 " + props.getWhitelist().getPaths());
        // T-GW-009（claude 外评处置补强）：Java 默认清单（yml 键丢失/Nacos 空覆盖时的兜底回退位）
        // 与 yml 同源同步——删除默认条目时本断言红，防三载体（yml/默认值/密钥豁免）漂移回归
        var defaults = new GatewayProperties().getWhitelist().getPaths();
        assertThat(wl).doesNotContain("/public/**", "/captcha/**");
        assertThat(defaults).doesNotContain("/public/**", "/captcha/**");
        // T-ACCESS-165：公告自服务两端点随通知能力移除（yml 与 Java 默认清单同查，防回潮）
        assertThat(wl).doesNotContain("/api/access/notice/my-notices", "/api/access/notice/read");
        assertThat(defaults).doesNotContain("/api/access/notice/my-notices", "/api/access/notice/read");
        assertThat(applicationContext.getEnvironment()
            .containsProperty("gateway.permission.unregistered-policy")).isFalse();
        assertTrue(defaults.contains("/api/access/user/reset-password"),
            "GatewayProperties.Whitelist.paths 默认值必须包含 /api/access/user/reset-password（与 yml 同源），实际 " + defaults);
        // T-ACCESS-175：条件表达式实时预检归入 authenticated-only-paths（须已登录+过租户门禁，免操作准入快照），不进白名单
        var authOnly = props.getPermission().getAuthenticatedOnlyPaths();
        var defaultAuthOnly = new GatewayProperties().getPermission().getAuthenticatedOnlyPaths();
        assertThat(authOnly).contains("/api/access/permission-condition/check-expression");
        assertThat(defaultAuthOnly).contains("/api/access/permission-condition/check-expression");
        assertThat(wl).doesNotContain("/api/access/permission-condition/check-expression");
        assertThat(defaults).doesNotContain("/api/access/permission-condition/check-expression");
        // Spring 应用名（Nacos 服务名）配置加载
        String appName = applicationContext.getEnvironment().getProperty("spring.application.name");
        assertTrue("gateway".equals(appName), "spring.application.name 必须为 gateway，实际 " + appName);
    }

    @Test
    @DisplayName("T-GW-007/T-GW-010 CORS 环境化绑定：默认四个环回 dev 形态 + credentials + 管理端口分离")
    void corsEnvironmentalizedAndManagementPortSplit() {
        GlobalCorsProperties cors = applicationContext.getBean(GlobalCorsProperties.class);
        CorsConfiguration cfg = cors.getCorsConfigurations().get("/**");
        assertNotNull(cfg, "globalcors /** 配置必须存在（yml 键 '[/**]' 经 Binder 绑定后 key 为 /**）");
        // T-GW-010 拍板四条全放：vite 代理 changeOrigin 只改写 Host 不删浏览器 Origin，经代理到达
        // Gateway 的请求按跨域 Origin 字面匹配白名单（localhost 与 127.0.0.1 是两个不同 Origin）；
        // 占位符默认值含逗号须正确切分为四条（防粘连成单条导致 8890/127.0.0.1 形态 403 回归）
        assertTrue(java.util.List.of(
                "http://localhost:8848", "http://localhost:8890",
                "http://127.0.0.1:8848", "http://127.0.0.1:8890")
            .equals(cfg.getAllowedOriginPatterns()),
            "allowed-origin-patterns 默认必须为四个环回 dev 形态（localhost/127.0.0.1 × 8848/8890，T-GW-010），实际 "
                + cfg.getAllowedOriginPatterns());
        assertTrue(cfg.getAllowedOriginPatterns().stream().noneMatch(p -> p.contains("*")),
            "默认白名单不得含通配（T-GW-007 通配+credentials 启动 fail-fast）");
        assertTrue(Boolean.TRUE.equals(cfg.getAllowCredentials()), "allow-credentials 默认 true");

        var env = applicationContext.getEnvironment();
        assertTrue("8081".equals(env.getProperty("management.server.port")),
            "management.server.port 默认 8081（独立管理端口），实际 " + env.getProperty("management.server.port"));
        assertTrue("127.0.0.1".equals(env.getProperty("management.server.address")),
            "management.server.address 默认 127.0.0.1（仅同机可达），实际 " + env.getProperty("management.server.address"));
    }

    @Test
    @DisplayName("T-ACCESS-180：内部身份凭证签名配置加载——密钥标识与 Ed25519 私钥经环境变量注入，短时有效期默认 60s")
    void gatewaySignaturePropertiesLoad() {
        GatewayProperties.Signature signature = applicationContext.getBean(GatewayProperties.class).getSignature();

        assertThat(signature.getActiveKid()).isEqualTo(SIGNING_KEYS.keyId);
        assertThat(signature.getPrivateKey()).isEqualTo(SIGNING_KEYS.privateKey());
        assertThat(signature.getTimeToLive()).isEqualTo(java.time.Duration.ofSeconds(60));
        // 私钥可解析且与测试公钥配对；装配出的签发过滤器即用这把私钥
        var keyPair = SIGNING_KEYS.keyPair;
        assertThat(cn.ac.fage.accessmesh.perm.common.security.Ed25519Keys.parsePrivateKey(signature.getPrivateKey()))
            .isEqualTo(keyPair.getPrivate());
        assertNotNull(applicationContext.getBean(SignatureEnrichFilter.class));
        assertNotNull(applicationContext.getBean(PathNormalizationFilter.class));
        // 对称签名密钥与可配置请求头名已随协议切换移除
        assertThat(applicationContext.getEnvironment().containsProperty("gateway.signature.secret")).isFalse();
        assertThat(applicationContext.getEnvironment().containsProperty("gateway.signature.timestamp-header-name")).isFalse();
    }

    @Test
    @DisplayName("T-ACCESS-180：清洗清单（yml 与 Java 默认值同源）含凭证头，不再含旧时间戳头")
    void headerCleanListCoversIdentityCredential() {
        assertThat(applicationContext.getBean(GatewayProperties.class).getHeader().getClean())
            .contains("X-User-Id", "X-Tenant-Id", "X-User-Type", "X-User-Signature",
                "X-Signature-Expires-At", "X-Signature-Key-Id")
            .doesNotContain("X-Signature-Timestamp");
        assertThat(new GatewayProperties().getHeader().getClean())
            .contains("X-User-Type", "X-User-Signature", "X-Signature-Expires-At", "X-Signature-Key-Id")
            .doesNotContain("X-Signature-Timestamp");
    }

    @Test
    @DisplayName("T-ACCESS-176：可下发条件的网关本地求值装配——共享 CEL 运行时与匹配器（时区由快照单源下发，网关无独立时区配置）")
    void localConditionEvaluationWiring() {
        assertNotNull(applicationContext.getBean(cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime.class));
        assertNotNull(applicationContext.getBean(cn.ac.fage.accessmesh.gateway.service.InterfaceAdmissionMatcher.class));
        assertTrue(applicationContext.getBeansOfType(java.time.ZoneId.class).isEmpty(),
            "条件时区由 access-service 经快照单源下发，网关不独立装配 ZoneId");
        assertTrue(applicationContext.getEnvironment().getProperty("access.condition.timezone") == null,
            "网关默认配置不得声明独立的 access.condition.timezone，避免与 access-service 漂移");
    }
}
