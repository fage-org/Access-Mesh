package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.it.TenantTestSupport;
import cn.ac.fage.accessmesh.access.support.OAuth2CredentialFixtures;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.dev33.satoken.secure.BCrypt;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.net.URLDecoder;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * 标准 OAuth2/OIDC 协议面的容器回归（T-ACCESS-183）：真实 PostgreSQL、Redis 与 Spring Authorization Server。
 * <p>
 * 独立上下文（需要测试专用的认证桥接与同意页地址）。授权端点的用户认证经请求头 {@code X-Test-User} 注入——
 * 真实的 Sa-Token 会话桥接属于 T-ACCESS-184。每个用例使用自己的来源 IP 与客户端，互不占限流配额。
 * </p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Tag("testcontainers")
@Testcontainers(disabledWithoutDocker = true)
@Import(OAuth2ProtocolPgIT.HeaderAuthenticationBridge.class)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false", "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false", "accessmesh.sync.scheduler.enabled=false",
    "access.platform.bootstrap.enabled=false", "access.tenant.gate-repair.enabled=false",
    // 令牌端点限流调小以验证两个维度：单个主体（租户加客户端）放行 16 次，单个来源 IP 放行 20 次
    "access.auth.rate-limit.oauth2-token.subject.limit=16",
    "access.auth.rate-limit.oauth2-token.ip.limit=20",
    // 同意页地址：验证「需要同意时重定向到同意页并带参数」；同意提交本身直接 POST 授权端点
    "access.oauth2.server.consent-page=https://app.example.com/oauth2/consent"
})
class OAuth2ProtocolPgIT {

    private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

    private static final String ISSUER_PREFIX = "http://127.0.0.1:9100/oauth2/";
    private static final String TEST_KID = "access-service-test-kid";
    private static final String TENANT = TenantTestSupport.CODE;
    private static final String TENANT_2 = TenantTestSupport.CODE + "-2";
    private static final String REDIRECT_URI = "https://app.example/callback";
    private static final String CONSENT_PAGE = "https://app.example.com/oauth2/consent";
    private static final String USER_NAME = "协议测试用户";
    private static final String APP_SECRET = "app-secret";
    private static final AtomicInteger IP_SEQUENCE = new AtomicInteger();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, OAuth2ProtocolPgIT.class);
    }

    /**
     * 测试专用的认证桥接：请求头 {@code X-Test-User} 指定用户 ID 即视为该用户已登录。会话绑定的代次默认取数据库的当前值；
     * 要模拟「会话落后于数据库」（桥接通过之前密码已改、租户代次已重置）时用 {@code X-Test-Credential-Version}、
     * {@code X-Test-Session-Epoch} 指定。
     */
    @TestConfiguration
    static class HeaderAuthenticationBridge {
        @Bean
        TenantAuthenticationBridge headerBridge(JdbcTemplate jdbc) {
            return (request, tenant) -> {
                String userId = request.getHeader("X-Test-User");
                if (userId == null || userId.isBlank()) {
                    return null;
                }
                Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(userId, "n/a",
                    List.of(new SimpleGrantedAuthority("ROLE_USER")));
                long epoch = stamped(request, "X-Test-Session-Epoch", tenant.sessionEpoch());
                long credentialVersion = stamped(request, "X-Test-Credential-Version", jdbc.queryForObject(
                    "SELECT credential_version FROM sys_user WHERE id = ?", Long.class, Long.valueOf(userId)));
                return new TenantAuthenticationBridge.TenantSession(authentication, epoch, credentialVersion);
            };
        }

        private static long stamped(HttpServletRequest request, String header, long current) {
            String value = request.getHeader(header);
            return value == null ? current : Long.parseLong(value);
        }
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private OAuth2AuthorizationCleanup cleanup;
    @Autowired
    private DataSource dataSource;
    /** 只为故障注入：让「组装 userinfo 声明」那一次读用户失败。其余时候是真实的领域服务。 */
    @MockitoSpyBean
    private UserDomainService users;
    /** 只为故障注入：让撤销黑名单的一次写入失败。其余时候是真实的黑名单。 */
    @MockitoSpyBean
    private OAuth2TokenBlacklist blacklist;

    /** 本用例的来源 IP（每个用例唯一）与用户。 */
    private String ip;
    private long userId;

    @BeforeEach
    void fixtures() {
        TenantTestSupport.enableFixture(jdbc, redis, 1L);
        TenantTestSupport.enableFixture(jdbc, redis, 2L);
        int sequence = IP_SEQUENCE.incrementAndGet();
        this.ip = "10.183." + (sequence >> 8) + "." + (sequence & 0xFF);
        this.userId = insertUser(1L);
    }

    // ------------------------------------------------------------------ 发现与密钥

    @Test
    @DisplayName("发现文档与 JWKS 按租户路径提供：只宣告实际启用的能力，响应禁止缓存且不创建会话")
    void discoveryAndJwksAreServedPerTenant() throws Exception {
        MockHttpServletResponse discovery = perform(get(path(TENANT, ".well-known/openid-configuration")));
        assertThat(discovery.getStatus()).isEqualTo(200);
        JsonNode document = JSON.readTree(discovery.getContentAsString(StandardCharsets.UTF_8));
        assertThat(document.path("issuer").asText()).isEqualTo(ISSUER_PREFIX + TENANT);
        assertThat(document.path("authorization_endpoint").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/authorize");
        assertThat(document.path("token_endpoint").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/token");
        assertThat(document.path("userinfo_endpoint").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/userinfo");
        assertThat(document.path("jwks_uri").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/jwks");
        assertThat(document.path("introspection_endpoint").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/introspect");
        assertThat(document.path("revocation_endpoint").asText()).isEqualTo(ISSUER_PREFIX + TENANT + "/revoke");
        assertThat(texts(document.path("grant_types_supported")))
            .containsExactly("authorization_code", "refresh_token", "client_credentials");
        assertThat(texts(document.path("token_endpoint_auth_methods_supported")))
            .containsExactly("client_secret_basic", "client_secret_post", "none");
        assertThat(texts(document.path("revocation_endpoint_auth_methods_supported")))
            .containsExactly("client_secret_basic", "client_secret_post", "none");
        assertThat(texts(document.path("introspection_endpoint_auth_methods_supported")))
            .containsExactly("client_secret_basic", "client_secret_post");
        assertThat(texts(document.path("code_challenge_methods_supported"))).containsExactly("S256");
        assertThat(texts(document.path("id_token_signing_alg_values_supported"))).containsExactly("RS256");
        // 协议层支持的范围列全（OIDC Discovery）：客户端仍只能申请自己登记过的子集
        assertThat(texts(document.path("scopes_supported"))).containsExactly("openid", "profile", "email", "phone");
        // 没有启用的能力不得出现在文档里
        assertThat(document.has("end_session_endpoint")).isFalse();
        assertThat(document.has("registration_endpoint")).isFalse();
        assertThat(document.has("dpop_signing_alg_values_supported")).isFalse();
        assertThat(document.has("tls_client_certificate_bound_access_tokens")).isFalse();
        assertThat(document.has("device_authorization_endpoint")).isFalse();
        assertProtocolResponse(discovery);

        // 第二个租户有自己的 Issuer
        JsonNode other = JSON.readTree(perform(get(path(TENANT_2, ".well-known/openid-configuration")))
            .getContentAsString(StandardCharsets.UTF_8));
        assertThat(other.path("issuer").asText()).isEqualTo(ISSUER_PREFIX + TENANT_2);
        assertThat(other.path("jwks_uri").asText()).isEqualTo(ISSUER_PREFIX + TENANT_2 + "/jwks");

        MockHttpServletResponse jwks = perform(get(path(TENANT, "jwks")));
        assertThat(jwks.getStatus()).isEqualTo(200);
        JsonNode keys = JSON.readTree(jwks.getContentAsString(StandardCharsets.UTF_8)).path("keys");
        assertThat(keys).hasSize(1);
        assertThat(keys.get(0).path("kty").asText()).isEqualTo("RSA");
        assertThat(keys.get(0).path("kid").asText()).isEqualTo(TEST_KID);
        assertThat(keys.get(0).path("use").asText()).isEqualTo("sig");
        assertThat(keys.get(0).path("alg").asText()).isEqualTo("RS256");
        // JWKS 只发布公钥
        assertThat(keys.get(0).has("d")).isFalse();
        assertThat(keys.get(0).path("n").asText()).isNotBlank();
        assertProtocolResponse(jwks);
    }

    @Test
    @DisplayName("不带租户段、杂散前缀、未提供的端点、查不到或已停用的租户一律 404，且应答相同")
    void malformedPathsUnknownTenantsAndRetiredEndpointsAreRejected() throws Exception {
        String clientId = newClientId();
        insertClient(1L, clientId, "secret", "CONFIDENTIAL", "client_credentials", "orders", null, 300, 600);
        jdbc.update("INSERT INTO sys_tenant (id, code, name, status, session_epoch) VALUES (?, ?, ?, 0, 1)",
            903L, TENANT + "-903", "已停用租户");
        int authorizationsBefore = countAuthorizations();

        List<String> rejected = List.of(
            "/oauth2",
            "/oauth2/",
            "/oauth2/token",
            "/oauth2/" + TENANT + "/token/extra",
            "/oauth2/prefix/" + TENANT + "/authorize",
            "/oauth2/NO-SUCH-TENANT/token",
            "/oauth2/" + TENANT + "-903/token",
            "/oauth2/" + TENANT + "/connect/logout",
            "/oauth2/" + TENANT + "/connect/register",
            "/oauth2/" + TENANT + "/par",
            "/oauth2/" + TENANT + "/authorize/.well-known/openid-configuration");
        for (String rejectedPath : rejected) {
            // 带有效客户端凭证：请求同样到不了令牌端点，不会被消费
            MockHttpServletResponse response = perform(post(rejectedPath)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "client_credentials")
                .header("Authorization", basic(clientId, "secret")));
            assertThat(response.getStatus()).as(rejectedPath).isEqualTo(404);
            assertThat(response.getContentAsString(StandardCharsets.UTF_8)).as(rejectedPath)
                .isEqualTo("{\"error\":\"invalid_request\",\"error_description\":\"Unknown tenant or OAuth2 endpoint\"}");
            assertProtocolResponse(response);
        }
        assertThat(countAuthorizations()).as("被拒的请求不产生任何授权记录").isEqualTo(authorizationsBefore);
    }

    // ------------------------------------------------------------------ client_credentials

    @Test
    @DisplayName("client_credentials 签发服务主体令牌：sub=client_id、subject_type=SERVICE、tid，不签发刷新令牌")
    void clientCredentialsIssuesServiceTokenWithoutRefreshToken() throws Exception {
        String clientId = newClientId();
        insertClient(1L, clientId, "service-secret", "CONFIDENTIAL", "client_credentials,refresh_token",
            "orders", "orders-api", 300, 600);

        // 申请未登记的范围：拒绝
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "client_credentials", "scope", "orders payroll"), clientId, "service-secret", 400,
            "invalid_scope");

        JsonNode token = token(path(TENANT, "token"),
            Map.of("grant_type", "client_credentials", "scope", "orders"), clientId, "service-secret");
        assertThat(token.path("token_type").asText()).isEqualTo("Bearer");
        // 剩余有效期按秒截断：签发与应答之间有毫秒级流逝，299 或 300
        assertThat(token.path("expires_in").asLong()).isBetween(299L, 300L);
        assertThat(token.path("scope").asText()).isEqualTo("orders");
        assertThat(token.has("refresh_token")).as("服务主体没有需要续期的委托").isFalse();
        assertThat(token.has("id_token")).isFalse();

        SignedJWT access = SignedJWT.parse(token.path("access_token").asText());
        assertThat(access.getHeader().getKeyID()).isEqualTo(TEST_KID);
        assertThat(access.verify(new RSASSAVerifier(publicKeyOf(TEST_KID)))).as("验签公钥取自 JWKS").isTrue();
        var claims = access.getJWTClaimsSet();
        assertThat(claims.getIssuer()).isEqualTo(ISSUER_PREFIX + TENANT);
        assertThat(claims.getSubject()).isEqualTo(clientId);
        assertThat(claims.getAudience()).as("客户端登记了受众才写 aud").containsExactly("orders-api");
        assertThat(claims.getStringClaim("tid")).isEqualTo("1");
        assertThat(claims.getStringClaim("subject_type")).isEqualTo("SERVICE");
        assertThat(claims.getStringClaim("se")).isEqualTo("1");
        assertThat(claims.getStringClaim("client_id")).isEqualTo(clientId);
        assertThat(claims.getStringClaim("scope")).isEqualTo("orders");
        assertThat(claims.getClaim("chain_iat")).isNull();
        assertThat(claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()).isEqualTo(300_000L);

        // 自省：令牌仍然有效
        JsonNode introspected = token(path(TENANT, "introspect"),
            Map.of("token", token.path("access_token").asText()), clientId, "service-secret");
        assertThat(introspected.path("active").asBoolean()).isTrue();
        assertThat(introspected.path("sub").asText()).isEqualTo(clientId);
        assertThat(introspected.path("client_id").asText()).isEqualTo(clientId);

        // 服务主体令牌不能访问 userinfo：没有 openid 范围时 403
        MockHttpServletResponse withoutOpenid = perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + token.path("access_token").asText()));
        assertThat(withoutOpenid.getStatus()).isEqualTo(403);
        assertThat(JSON.readTree(withoutOpenid.getContentAsString(StandardCharsets.UTF_8)).path("error").asText())
            .isEqualTo("insufficient_scope");

        // 就算客户端登记了 openid 并申请到，服务主体也不是用户：401
        String openidClient = newClientId();
        insertClient(1L, openidClient, "service-secret", "CONFIDENTIAL", "client_credentials", "openid,orders", null,
            300, 600);
        JsonNode openidToken = token(path(TENANT, "token"),
            Map.of("grant_type", "client_credentials", "scope", "openid orders"), openidClient, "service-secret");
        MockHttpServletResponse serviceOpenid = perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + openidToken.path("access_token").asText()));
        assertThat(serviceOpenid.getStatus()).isEqualTo(401);
        assertThat(JSON.readTree(serviceOpenid.getContentAsString(StandardCharsets.UTF_8)).path("error").asText())
            .isEqualTo("invalid_token");
    }

    // ------------------------------------------------------------------ 授权码 + PKCE + OIDC

    @Test
    @DisplayName("授权码 + PKCE：签发访问令牌、刷新令牌与 ID 令牌（声明齐全、验签通过），userinfo 按范围返回声明")
    void authorizationCodeWithPkceIssuesTokensAndUserInfo() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid,profile,email,phone", null, 600, 1200);
        consent(clientRow, "openid,email,profile");

        Pkce pkce = Pkce.generate();
        MockHttpServletResponse authorize = perform(authorize(TENANT, userId, clientId, "openid profile email", pkce,
            "nonce-1", "state-1"));
        String redirect = redirectOf(authorize);
        String code = queryParam(redirect, "code");
        assertThat(code).isNotBlank();
        assertThat(queryParam(redirect, "state")).isEqualTo("state-1");
        assertThat(redirect).startsWith(REDIRECT_URI + "?");

        JsonNode token = token(path(TENANT, "token"), Map.of(
            "grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT_URI,
            "code_verifier", pkce.verifier()), clientId, APP_SECRET);
        assertThat(token.path("token_type").asText()).isEqualTo("Bearer");
        assertThat(token.path("scope").asText().split(" ")).containsExactlyInAnyOrder("openid", "profile", "email");
        assertThat(token.path("refresh_token").asText()).isNotBlank();

        SignedJWT access = SignedJWT.parse(token.path("access_token").asText());
        assertThat(access.getHeader().getKeyID()).isEqualTo(TEST_KID);
        assertThat(access.verify(new RSASSAVerifier(publicKeyOf(TEST_KID)))).isTrue();
        var claims = access.getJWTClaimsSet();
        assertThat(claims.getSubject()).isEqualTo(String.valueOf(userId));
        assertThat(claims.getAudience()).isEmpty();
        assertThat(claims.getStringClaim("tid")).isEqualTo("1");
        assertThat(claims.getStringClaim("subject_type")).isEqualTo("USER");
        assertThat(claims.getStringClaim("se")).isEqualTo("1");
        assertThat(claims.getStringClaim("cv")).isEqualTo("1");
        assertThat(claims.getStringClaim("client_id")).isEqualTo(clientId);
        assertThat(claims.getStringClaim("scope")).isEqualTo("email openid profile");
        assertThat(claims.getLongClaim("chain_exp") - claims.getLongClaim("chain_iat"))
            .as("委托链期限 = 签发授权码时客户端的 refreshTokenTtl").isEqualTo(1200L);
        assertThat(claims.getExpirationTime().getTime() - claims.getIssueTime().getTime()).isEqualTo(600_000L);
        long chainIssuedAt = claims.getLongClaim("chain_iat");

        SignedJWT idToken = SignedJWT.parse(token.path("id_token").asText());
        assertThat(idToken.getHeader().getKeyID()).isEqualTo(TEST_KID);
        assertThat(idToken.verify(new RSASSAVerifier(publicKeyOf(TEST_KID)))).isTrue();
        var idClaims = idToken.getJWTClaimsSet();
        assertThat(idClaims.getIssuer()).isEqualTo(ISSUER_PREFIX + TENANT);
        assertThat(idClaims.getSubject()).isEqualTo(String.valueOf(userId));
        assertThat(idClaims.getAudience()).containsExactly(clientId);
        assertThat(idClaims.getStringClaim("azp")).isEqualTo(clientId);
        assertThat(idClaims.getStringClaim("nonce")).isEqualTo("nonce-1");
        assertThat(idClaims.getStringClaim("tid")).isEqualTo("1");
        assertThat(idClaims.getClaim("sid")).as("协议面不创建会话，没有会话标识").isNull();

        // userinfo：按访问令牌已授权的范围开放声明
        MockHttpServletResponse userinfo = perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + token.path("access_token").asText()));
        assertThat(userinfo.getStatus()).isEqualTo(200);
        JsonNode info = JSON.readTree(userinfo.getContentAsString(StandardCharsets.UTF_8));
        assertThat(info.path("sub").asText()).isEqualTo(String.valueOf(userId));
        assertThat(info.path("name").asText()).isEqualTo(USER_NAME);
        assertThat(info.path("preferred_username").asText()).startsWith("oauth2-protocol-");
        assertThat(info.path("email").asText()).endsWith("@example.com");
        assertThat(info.has("phone_number")).isFalse();

        // 授权记录带着委托链事实持久化，供之后的兑换、刷新与自省核对
        Map<String, Object> facts = jdbc.queryForMap(
            "SELECT (attributes::jsonb ->> 'accessmesh.user_id') AS user_id,"
                + " (attributes::jsonb ->> 'accessmesh.chain_exp') AS chain_exp"
                + " FROM oauth2_authorization WHERE authorization_code_value = ? OR access_token_value = ?",
            code, token.path("access_token").asText());
        assertThat(facts.get("user_id")).isEqualTo(String.valueOf(userId));
        assertThat(Long.parseLong((String) facts.get("chain_exp"))).isEqualTo(chainIssuedAt + 1200);
    }

    @Test
    @DisplayName("需要用户同意时重定向到同意页并带参数；同意按「客户端 + 用户」记住，之后的同范围授权不再询问")
    void consentIsRequestedOnceAndRemembered() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid,profile,email", null, 600, 1200);
        Pkce pkce = Pkce.generate();

        MockHttpServletResponse consentRedirect = perform(authorize(TENANT, userId, clientId, "openid profile", pkce,
            "nonce-c", "state-c"));
        String consentTarget = redirectOf(consentRedirect);
        assertThat(consentTarget).startsWith(CONSENT_PAGE + "?");
        assertThat(queryParam(consentTarget, "client_id")).isEqualTo(clientId);
        assertThat(queryParam(consentTarget, "scope")).as("范围参数解码后按空格分隔").isEqualTo("openid profile");
        String pendingState = queryParam(consentTarget, "state");
        assertThat(pendingState).isNotBlank();
        // 等待同意的授权请求落库（只有 state，没有任何令牌）
        Map<String, Object> pending = jdbc.queryForMap(
            "SELECT state, authorization_code_value, access_token_value, refresh_token_value"
                + " FROM oauth2_authorization WHERE registered_client_id = ? AND principal_name = ?",
            String.valueOf(clientRow), String.valueOf(userId));
        assertThat(pending.get("state")).isEqualTo(pendingState);
        assertThat(pending.get("authorization_code_value")).isNull();
        assertThat(pending.get("access_token_value")).isNull();
        assertThat(pending.get("refresh_token_value")).isNull();

        // 同意提交：授权端点的 POST，带 client_id、state 与同意的范围（openid 自动通过）
        MockHttpServletResponse approved = perform(post(path(TENANT, "authorize"))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("client_id", clientId)
            .param("state", pendingState)
            .param("scope", "profile")
            .header("X-Test-User", String.valueOf(userId)));
        assertThat(redirectOf(approved)).startsWith(REDIRECT_URI + "?");

        JsonNode token = token(path(TENANT, "token"), Map.of(
            "grant_type", "authorization_code", "code", queryParam(approved.getRedirectedUrl(), "code"),
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, APP_SECRET);
        assertThat(token.path("scope").asText()).isEqualTo("openid profile");
        assertThat(jdbc.queryForObject(
            "SELECT authorities FROM oauth2_authorization_consent WHERE registered_client_id = ? AND principal_name = ?",
            String.class, String.valueOf(clientRow), String.valueOf(userId)).split(",")).as("同意提交后记住的范围")
                .containsExactlyInAnyOrder("SCOPE_openid", "SCOPE_profile");

        // 同范围再来：不再询问，直接签发授权码
        Pkce again = Pkce.generate();
        MockHttpServletResponse second = perform(authorize(TENANT, userId, clientId, "openid profile", again,
            "nonce-d", "state-d"));
        assertThat(redirectOf(second)).startsWith(REDIRECT_URI + "?");
        assertThat(queryParam(second.getRedirectedUrl(), "code")).isNotBlank();
        // 多要一个没同意过的范围：回到同意页
        Pkce wider = Pkce.generate();
        MockHttpServletResponse widerRedirect = perform(authorize(TENANT, userId, clientId, "openid profile email",
            wider, "nonce-e", "state-e"));
        assertThat(redirectOf(widerRedirect)).startsWith(CONSENT_PAGE + "?");
    }

    @Test
    @DisplayName("未登录的授权请求被拒绝且不签发授权码；未知客户端与非法回调地址直接应答协议错误 JSON")
    void unauthenticatedAndInvalidAuthorizationRequestsAreRejected() throws Exception {
        String clientId = newClientId();
        insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid,profile", null, 600, 1200);
        consent(jdbc.queryForObject("SELECT id FROM sys_oauth2_client WHERE client_id = ?", Long.class, clientId),
            "openid,profile");
        Pkce pkce = Pkce.generate();

        int beforeAnonymous = countAuthorizations();
        MockHttpServletResponse anonymous = perform(authorizationRequest(TENANT, clientId, "openid", pkce, "n", "s"));
        assertThat(anonymous.getStatus()).as("协议面没有登录页，未认证即拒绝").isEqualTo(401);
        assertThat(anonymous.getRedirectedUrl()).isNull();
        assertThat(countAuthorizations()).as("未认证的授权请求不落库").isEqualTo(beforeAnonymous);

        // 持有访问令牌不能替用户发起新授权：授权端点不读 Bearer
        String clientId2 = newClientId();
        insertClient(1L, clientId2, "service-secret", "CONFIDENTIAL", "client_credentials", "orders", null, 300, 600);
        JsonNode serviceToken = token(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            clientId2, "service-secret");
        int authorizationsBefore = countAuthorizations();
        MockHttpServletResponse withBearer = perform(authorizationRequest(TENANT, clientId, "openid", pkce, "n", "s")
            .header("Authorization", "Bearer " + serviceToken.path("access_token").asText()));
        assertThat(withBearer.getStatus()).isEqualTo(401);
        assertThat(withBearer.getRedirectedUrl()).isNull();
        assertThat(countAuthorizations()).isEqualTo(authorizationsBefore);

        // 回调地址不合法：不能重定向，直接应答协议错误 JSON
        MockHttpServletResponse badRedirect = perform(get(path(TENANT, "authorize"))
            .queryParam("response_type", "code").queryParam("client_id", clientId)
            .queryParam("redirect_uri", "https://evil.example/callback").queryParam("scope", "openid")
            .queryParam("state", "s").queryParam("code_challenge", pkce.challenge())
            .queryParam("code_challenge_method", "S256").header("X-Test-User", String.valueOf(userId)));
        assertThat(badRedirect.getStatus()).isEqualTo(400);
        JsonNode error = JSON.readTree(badRedirect.getContentAsString(StandardCharsets.UTF_8));
        assertThat(error.path("error").asText()).isEqualTo("invalid_request");
        assertThat(error.path("error_description").asText()).isNotBlank();
        assertThat(badRedirect.getRedirectedUrl()).isNull();

        // 未知客户端：同样是直接的协议错误 JSON
        MockHttpServletResponse unknownClient = perform(get(path(TENANT, "authorize"))
            .queryParam("response_type", "code").queryParam("client_id", "no-such-client")
            .queryParam("redirect_uri", REDIRECT_URI).queryParam("scope", "openid").queryParam("state", "s")
            .queryParam("code_challenge", pkce.challenge()).queryParam("code_challenge_method", "S256")
            .header("X-Test-User", String.valueOf(userId)));
        assertThat(unknownClient.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(unknownClient.getContentAsString(StandardCharsets.UTF_8)).path("error").asText())
            .isEqualTo("invalid_request");
    }

    // ------------------------------------------------------------------ 跨租户隔离

    @Test
    @DisplayName("授权码按会话绑定的凭据代次盖章：桥接通过之后密码被重置（数据库代次已变），旧会话签出的授权码兑换被拒")
    void authorizationCodeIsStampedWithTheSessionsOwnCredentialVersion() throws Exception {
        String clientId = newClientWithConsent();
        // 会话建立时凭据代次是 1；桥接通过之后、授权码落库之前密码被重置，数据库里已经是 2
        jdbc.update("UPDATE sys_user SET credential_version = 2 WHERE id = ?", userId);
        Pkce pkce = Pkce.generate();
        String code = queryParam(redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s")
            .header("X-Test-Credential-Version", "1"))), "code");

        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "authorization_code", "code", code,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, APP_SECRET, 400, "invalid_grant");
    }

    @Test
    @DisplayName("授权码按会话绑定的租户会话代次盖章：桥接通过之后租户代次被重置，旧会话签出的授权码兑换被拒")
    void authorizationCodeIsStampedWithTheSessionsOwnEpoch() throws Exception {
        String clientId = newClientWithConsent();
        // 会话建立时租户代次是 0；桥接通过之后租户代次被重置为当前值 1，旧会话随全部会话一起被吊销
        Pkce pkce = Pkce.generate();
        String code = queryParam(redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s")
            .header("X-Test-Session-Epoch", "0"))), "code");

        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "authorization_code", "code", code,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, APP_SECRET, 400, "invalid_grant");
    }

    @Test
    @DisplayName("跨租户同名客户端互不可见：授权码、访问令牌与刷新令牌都不能借道另一租户的路径使用")
    void crossTenantSameClientIdIsIsolated() throws Exception {
        String clientId = newClientId();
        insertClient(1L, clientId, "secret-1", "CONFIDENTIAL", "authorization_code,refresh_token", "openid", null, 600, 1200);
        long client2 = insertClient(2L, clientId, "secret-2", "CONFIDENTIAL", "authorization_code,refresh_token", "openid", null, 600, 1200);
        long user2 = insertUser(2L);
        consent(jdbc.queryForObject("SELECT id FROM sys_oauth2_client WHERE tenant_id = 1 AND client_id = ?",
            Long.class, clientId), "openid");
        consent(client2, "openid");

        Pkce pkce = Pkce.generate();
        String code1 = queryParam(redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s"))),
            "code");
        // 租户 1 的授权码拿到租户 2 的路径上，凭租户 2 同名客户端的密钥兑换：拒绝
        assertTokenError(path(TENANT_2, "token"), Map.of("grant_type", "authorization_code", "code", code1,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, "secret-2", 400, "invalid_grant");
        // 租户 1 路径上用租户 2 的密钥：客户端认证失败
        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "authorization_code", "code", code1,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, "secret-2", 401, "invalid_client");

        JsonNode tokens1 = token(path(TENANT, "token"), Map.of("grant_type", "authorization_code", "code", code1,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, "secret-1");
        String accessToken1 = tokens1.path("access_token").asText();
        String refreshToken1 = tokens1.path("refresh_token").asText();

        // 租户 1 的访问令牌访问租户 2 的 userinfo：拒绝；本租户放行
        MockHttpServletResponse crossUserinfo = perform(get(path(TENANT_2, "userinfo"))
            .header("Authorization", "Bearer " + accessToken1));
        assertThat(crossUserinfo.getStatus()).isEqualTo(401);
        assertThat(crossUserinfo.getHeader(HttpHeaders.WWW_AUTHENTICATE)).contains("invalid_token");
        assertThat(perform(get(path(TENANT, "userinfo")).header("Authorization", "Bearer " + accessToken1)).getStatus())
            .isEqualTo(200);

        // 租户 1 的刷新令牌拿到租户 2 的路径上刷新：拒绝；本租户放行
        assertTokenError(path(TENANT_2, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", refreshToken1), clientId, "secret-2", 400, "invalid_grant");
        JsonNode refreshed = token(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", refreshToken1), clientId, "secret-1");
        assertThat(refreshed.path("refresh_token").asText()).isNotBlank();

        // 租户 2 自己的流程照常
        Pkce pkce2 = Pkce.generate();
        String code2 = queryParam(
            redirectOf(perform(authorize(TENANT_2, user2, clientId, "openid", pkce2, "n", "s"))), "code");
        JsonNode tokens2 = token(path(TENANT_2, "token"), Map.of("grant_type", "authorization_code", "code", code2,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce2.verifier()), clientId, "secret-2");
        assertThat(SignedJWT.parse(tokens2.path("access_token").asText()).getJWTClaimsSet().getIssuer())
            .isEqualTo(ISSUER_PREFIX + TENANT_2);
        assertThat(SignedJWT.parse(tokens2.path("access_token").asText()).getJWTClaimsSet().getStringClaim("tid"))
            .isEqualTo("2");
    }

    // ------------------------------------------------------------------ 原子单次消费

    @Test
    @DisplayName("并发兑换互不阻塞：一次兑换只占一条数据库连接，并发数超过连接池上限时也不互相等待")
    void concurrentExchangesDoNotStarveTheConnectionPool() throws Exception {
        int concurrency = 6;
        assertThat(((HikariDataSource) dataSource).getMaximumPoolSize())
            .as("用例前提：连接池上限小于并发数，一次兑换若占两条连接就会互相等待").isLessThan(concurrency);
        String clientId = newClientWithConsent();
        List<Pkce> pkces = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        for (int index = 0; index < concurrency; index++) {
            Pkce pkce = Pkce.generate();
            pkces.add(pkce);
            codes.add(queryParam(
                redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s-pool-" + index))),
                "code"));
        }

        Map<Integer, Integer> statuses = race(concurrency, index -> form(path(TENANT, "token"), Map.of(
            "grant_type", "authorization_code", "code", codes.get(index), "redirect_uri", REDIRECT_URI,
            "code_verifier", pkces.get(index).verifier()), clientId, APP_SECRET));
        assertThat(statuses).containsOnlyKeys(200);
    }

    @Test
    @DisplayName("同一枚授权码、同一枚刷新令牌被并发使用时只有一次成功")
    void authorizationCodeAndRefreshTokenAreSingleUseUnderConcurrency() throws Exception {
        String clientId = newClientWithConsent();
        long clientRow = jdbc.queryForObject("SELECT id FROM sys_oauth2_client WHERE tenant_id = 1 AND client_id = ?",
            Long.class, clientId);
        Pkce pkce = Pkce.generate();
        String code = queryParam(
            redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s"))), "code");

        Map<Integer, Integer> exchange = race(6, index -> form(path(TENANT, "token"), Map.of(
            "grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT_URI,
            "code_verifier", pkce.verifier()), clientId, APP_SECRET));
        assertThat(exchange).as("授权码只能兑换一次").containsEntry(200, 1).containsEntry(400, 5).hasSize(2);
        String issuedAccessToken = jdbc.queryForObject(
            "SELECT access_token_value FROM oauth2_authorization WHERE registered_client_id = ?", String.class,
            String.valueOf(clientRow));
        assertThat(introspect(TENANT, clientId, issuedAccessToken).path("active").asBoolean())
            .as("授权码被第二次兑换：它签出的令牌按重放处理，全部作废").isFalse();

        // 重新走一条完整的链；拿它的刷新令牌并发刷新
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        Map<Integer, Integer> refresh = race(6, index -> form(path(TENANT, "token"), Map.of(
            "grant_type", "refresh_token", "refresh_token", chain.refreshToken()), clientId, APP_SECRET));
        assertThat(refresh).as("刷新令牌只能使用一次，轮换后旧值作废").hasSize(2).containsEntry(200, 1)
            .containsEntry(400, 5);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM oauth2_authorization WHERE registered_client_id = ? AND refresh_token_value = ?",
            Long.class, String.valueOf(clientRow), chain.refreshToken())).isZero();
        // 刷新成功的那一次签出的令牌照常可用：并发刷新没有被当成重放
        String rotatedAccessToken = jdbc.queryForObject(
            "SELECT access_token_value FROM oauth2_authorization WHERE registered_client_id = ?"
                + " ORDER BY created_at DESC LIMIT 1",
            String.class, String.valueOf(clientRow));
        assertThat(perform(get(path(TENANT, "userinfo")).header("Authorization", "Bearer " + rotatedAccessToken))
            .getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("等行锁有上限：持锁的事务卡住时，并发刷新在等待上限后回 temporarily_unavailable，锁释放后照常使用")
    void rowLockWaitIsBounded() throws Exception {
        String clientId = newClientWithConsent();
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        Map<String, String> refresh = Map.of("grant_type", "refresh_token", "refresh_token", chain.refreshToken());
        long started = System.nanoTime();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                "SELECT id FROM oauth2_authorization WHERE refresh_token_value = ? FOR UPDATE")) {
                lock.setString(1, chain.refreshToken());
                lock.executeQuery();
            }
            assertTokenError(path(TENANT, "token"), refresh, clientId, APP_SECRET, 503, "temporarily_unavailable");
            holder.rollback();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .as("等待上限是 10 秒，另加请求处理余量").isLessThan(Duration.ofSeconds(25));

        // 等锁期间这枚刷新令牌没有被消费
        assertThat(token(path(TENANT, "token"), refresh, clientId, APP_SECRET).path("access_token").asText())
            .isNotBlank();
    }

    @Test
    @DisplayName("授权码重放与刷新交错：重放的善后之后这条授权不再留有可用的令牌，刷新先成功时它签出的访问令牌同样作废")
    void replayInterleavedWithRefreshLeavesNoLiveToken() throws Exception {
        String clientId = newClientWithConsent();
        Pkce pkce = Pkce.generate();
        String code = queryParam(redirectOf(perform(authorize(TENANT, userId, clientId, "openid", pkce, "n", "s"))),
            "code");
        Map<String, String> exchange = Map.of("grant_type", "authorization_code", "code", code,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier());
        JsonTokenChain issued = JsonTokenChain.of(token(path(TENANT, "token"), exchange, clientId, APP_SECRET));
        Map<String, String> refresh = Map.of("grant_type", "refresh_token", "refresh_token", issued.refreshToken());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<MockHttpServletResponse> replay;
        Future<MockHttpServletResponse> rotated;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT id FROM oauth2_authorization WHERE refresh_token_value = ? FOR UPDATE")) {
                lock.setString(1, issued.refreshToken());
                lock.executeQuery();
            }
            // 用例先占住这行记录：重放请求先排进锁队列、刷新请求后到，两个都在等锁时才放手。
            // 重放的判定与善后若不在同一个事务里，刷新会在两者之间提交，随后被善后的整行回写覆盖
            replay = pool.submit(() -> perform(form(path(TENANT, "token"), exchange, clientId, APP_SECRET)));
            awaitLockWaiters(1);
            rotated = pool.submit(() -> perform(form(path(TENANT, "token"), refresh, clientId, APP_SECRET)));
            awaitLockWaiters(2);
            holder.rollback();
        }
        try {
            MockHttpServletResponse replayed = replay.get(60, TimeUnit.SECONDS);
            MockHttpServletResponse refreshed = rotated.get(60, TimeUnit.SECONDS);

            assertTokenError(replayed, 400, "invalid_grant");
            assertThat(perform(get(path(TENANT, "userinfo"))
                .header("Authorization", "Bearer " + issued.accessToken())).getStatus())
                .as("重放之后原访问令牌作废").isEqualTo(401);
            if (refreshed.getStatus() == 200) {
                // 刷新排在重放之前提交：它签出的令牌随后的重放里一并作废，访问令牌另进黑名单
                JsonTokenChain rotatedChain = JsonTokenChain
                    .of(JSON.readTree(refreshed.getContentAsString(StandardCharsets.UTF_8)));
                assertThat(redis.hasKey("oauth2:blacklist:" + jtiOf(rotatedChain.accessToken())))
                    .as("刷新签出的访问令牌同样作废").isTrue();
                assertTokenError(path(TENANT, "token"), Map.of("grant_type", "refresh_token",
                    "refresh_token", rotatedChain.refreshToken()), clientId, APP_SECRET, 400, "invalid_grant");
            }
            else {
                // 重放先提交：刷新令牌已随重放作废，刷新被拒、不签发任何新令牌
                assertTokenError(refreshed, 400, "invalid_grant");
            }
        }
        finally {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ 存储故障时的应答

    @Test
    @DisplayName("刷新时旧访问令牌的黑名单写不进：轮换随事务回滚，旧令牌照常可用，重试成功后才作废旧访问令牌")
    void blacklistFailureRollsBackTheRefreshRotation() throws Exception {
        String clientId = newClientWithConsent();
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        String jti = jtiOf(chain.accessToken());
        Map<String, String> refresh = Map.of("grant_type", "refresh_token", "refresh_token", chain.refreshToken());
        // 旧访问令牌的黑名单写不进（Redis 故障）
        doThrow(new DataAccessResourceFailureException("redis")).when(this.blacklist).revoke(eq(jti), any());

        assertTokenError(path(TENANT, "token"), refresh, clientId, APP_SECRET, 503, "temporarily_unavailable");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization WHERE refresh_token_value = ?",
            Long.class, chain.refreshToken())).as("轮换没有落库：旧刷新令牌还在授权记录里").isEqualTo(1);

        // Redis 恢复：旧访问令牌没有被这次失败的刷新作废，旧刷新令牌照常可以再刷新
        doCallRealMethod().when(this.blacklist).revoke(eq(jti), any());
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + chain.accessToken())).getStatus()).isEqualTo(200);
        JsonTokenChain rotated = JsonTokenChain.of(token(path(TENANT, "token"), refresh, clientId, APP_SECRET));
        assertThat(rotated.refreshToken()).isNotEqualTo(chain.refreshToken());
        assertThat(redis.hasKey("oauth2:blacklist:" + jti)).as("重试成功后旧访问令牌进黑名单").isTrue();
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + chain.accessToken())).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("userinfo 组装声明时读用户失败：503 + temporarily_unavailable，响应里不带异常消息")
    void storageFailureWhileLoadingUserInfoIsAnsweredAsUnavailable() throws Exception {
        String clientId = newClientWithConsent();
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        // 一次 userinfo 请求读两次用户：核对令牌状态时一次（照常通过），组装声明时一次（这次失败）
        doCallRealMethod().doThrow(new DataAccessResourceFailureException("SELECT password FROM sys_user WHERE id = 42"))
            .when(this.users).selectValidById(1L, userId);

        MockHttpServletResponse userinfo = perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + chain.accessToken()));

        assertThat(userinfo.getStatus()).isEqualTo(503);
        assertThat(userinfo.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(
            "{\"error\":\"temporarily_unavailable\",\"error_description\":"
                + "\"The authorization server is currently unable to handle the request.\"}");
        assertProtocolResponse(userinfo);
    }

    @Test
    @DisplayName("自省核对撤销黑名单时读不到、撤销写黑名单失败：一律 503 + temporarily_unavailable，失败的撤销不留痕迹")
    void storageFailureIsAnsweredAsUnavailableOnIntrospectionAndRevocation() throws Exception {
        String clientId = newClientWithConsent();
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        String jti = jtiOf(chain.accessToken());

        doThrow(new DataAccessResourceFailureException("redis")).when(this.blacklist).isRevoked(jti);
        assertTokenError(path(TENANT, "introspect"), Map.of("token", chain.accessToken()), clientId, APP_SECRET, 503,
            "temporarily_unavailable");

        doCallRealMethod().when(this.blacklist).isRevoked(any());
        doThrow(new DataAccessResourceFailureException("redis")).when(this.blacklist).revoke(eq(jti), any());
        assertTokenError(path(TENANT, "revoke"), Map.of("token", chain.accessToken()), clientId, APP_SECRET, 503,
            "temporarily_unavailable");
        // 撤销没有落库：授权记录里的失效标记随事务回滚，令牌照常有效
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + chain.accessToken())).getStatus()).isEqualTo(200);
        assertThat(introspect(TENANT, clientId, chain.accessToken()).path("active").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("同意提交：同一 state 并发到达时只有一条签出授权码，其余回 invalid_request，不出现 503")
    void concurrentConsentSubmitsForTheSameStateProduceOneCode() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid,profile,email", null, 600, 1200);
        Pkce pkce = Pkce.generate();
        String state = queryParam(
            redirectOf(perform(authorize(TENANT, userId, clientId, "openid profile", pkce, "nonce-cc", "state-cc"))),
            "state");
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<MockHttpServletResponse> first;
        Future<MockHttpServletResponse> second;
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT id FROM oauth2_authorization WHERE state = ? FOR UPDATE")) {
                lock.setString(1, state);
                lock.executeQuery();
            }
            // 用例先占住这条等待同意的授权记录：两次提交都排进它的行锁队列之后才放手。
            // 提交不锁行的话，两次都读到「还没有同意记录」，随后一条主键冲突、或两枚授权码互相覆盖
            first = pool.submit(() -> perform(consentSubmit(clientId, state)));
            second = pool.submit(() -> perform(consentSubmit(clientId, state)));
            awaitLockWaiters(2);
            holder.rollback();
        }
        try {
            MockHttpServletResponse[] responses = { first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS) };
            MockHttpServletResponse approved = responses[0].getStatus() == 302 ? responses[0] : responses[1];
            MockHttpServletResponse rejected = responses[0].getStatus() == 302 ? responses[1] : responses[0];

            redirectOf(approved);
            assertTokenError(rejected, 400, "invalid_request");
            assertThat(rejected.getRedirectedUrl()).as("state 已经用掉，不能再重定向回客户端").isNull();
            // 签出的那枚授权码可以兑换；同意记录只有一条
            assertThat(JsonTokenChain.of(token(path(TENANT, "token"), Map.of("grant_type", "authorization_code",
                "code", queryParam(approved.getRedirectedUrl(), "code"), "redirect_uri", REDIRECT_URI,
                "code_verifier", pkce.verifier()), clientId, APP_SECRET)).accessToken()).isNotBlank();
            assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM oauth2_authorization_consent WHERE registered_client_id = ?", Long.class,
                String.valueOf(clientRow))).isEqualTo(1);
        }
        finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("同意提交等待行锁超时：503 + temporarily_unavailable，与令牌端点一致；等锁期间不留下同意记录，锁释放后照常提交")
    void consentLockWaitIsAnsweredAsUnavailable() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid,profile", null, 600, 1200);
        Pkce pkce = Pkce.generate();
        String pendingState = queryParam(redirectOf(perform(authorize(TENANT, userId, clientId, "openid profile", pkce,
            "nonce-l", "state-l"))), "state");
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                "SELECT id FROM oauth2_authorization WHERE state = ? FOR UPDATE")) {
                lock.setString(1, pendingState);
                lock.executeQuery();
            }
            assertTokenError(perform(consentSubmit(clientId, pendingState)), 503, "temporarily_unavailable");
            holder.rollback();
        }
        assertThat(countConsents(clientRow)).as("等锁超时的提交没有生效").isZero();

        // 锁释放后同一 state 照常提交
        assertThat(redirectOf(perform(consentSubmit(clientId, pendingState)))).startsWith(REDIRECT_URI + "?");
        assertThat(countConsents(clientRow)).isEqualTo(1);
    }

    private int countConsents(long clientRow) {
        return jdbc.queryForObject(
            "SELECT count(*) FROM oauth2_authorization_consent WHERE registered_client_id = ? AND principal_name = ?",
            Integer.class, String.valueOf(clientRow), String.valueOf(userId));
    }

    @Test
    @DisplayName("协议面不创建 Servlet 会话：带 openid 的授权请求、同意提交、兑换与 userinfo 都不产生会话")
    void protocolSurfaceNeverCreatesServletSession() throws Exception {
        String clientId = newClientWithConsent();
        AtomicReference<MockHttpServletRequest> seen = new AtomicReference<>();
        Pkce pkce = Pkce.generate();

        MockHttpServletRequestBuilder authorize = authorize(TENANT, userId, clientId, "openid", pkce, "n", "s");
        MockHttpServletResponse authorized = perform(authorize.with(capture(seen)));
        redirectOf(authorized);
        assertNoSession(seen.get(), "授权请求");

        JsonNode tokens = token(path(TENANT, "token"), Map.of("grant_type", "authorization_code", "code",
            queryParam(authorized.getRedirectedUrl(), "code"), "redirect_uri", REDIRECT_URI,
            "code_verifier", pkce.verifier()), clientId, APP_SECRET);

        MockHttpServletResponse userinfo = perform(get(path(TENANT, "userinfo"))
            .with(capture(seen)).header("Authorization", "Bearer " + tokens.path("access_token").asText()));
        assertThat(userinfo.getStatus()).isEqualTo(200);
        assertNoSession(seen.get(), "userinfo");
    }

    @Test
    @DisplayName("刷新令牌轮换：每次刷新换新令牌、旧值作废，有效期不超过委托链的绝对期限；链过期后必须重新授权")
    void refreshRotatesTokensWithinTheChainDeadline() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid", null, 120, 300);
        consent(clientRow, "openid");
        JsonNode first = exchange(TENANT, userId, clientId, APP_SECRET, "openid");
        long chainExp = SignedJWT.parse(first.path("access_token").asText()).getJWTClaimsSet().getLongClaim("chain_exp");
        String firstRefresh = first.path("refresh_token").asText();
        String firstAccess = first.path("access_token").asText();

        JsonNode second = token(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", firstRefresh), clientId, APP_SECRET);
        assertThat(second.path("access_token").asText()).isNotEqualTo(firstAccess);
        assertThat(second.path("refresh_token").asText()).isNotEqualTo(firstRefresh).isNotBlank();
        var secondClaims = SignedJWT.parse(second.path("access_token").asText()).getJWTClaimsSet();
        assertThat(secondClaims.getLongClaim("chain_iat")).isEqualTo(chainExp - 300);
        assertThat(secondClaims.getLongClaim("chain_exp")).isEqualTo(chainExp);
        assertThat(secondClaims.getExpirationTime().getTime()).isLessThanOrEqualTo(chainExp * 1000);
        // 被换下的旧访问令牌立即作废（授权记录里已查不到，离线验签的资源方靠黑名单看到）
        assertThat(redis.hasKey("oauth2:blacklist:"
            + SignedJWT.parse(firstAccess).getJWTClaimsSet().getJWTID())).as("轮换后旧访问令牌进黑名单").isTrue();
        assertThat(perform(get(path(TENANT, "userinfo")).header("Authorization", "Bearer " + firstAccess)).getStatus())
            .isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT refresh_token_expires_at <= to_timestamp(?) AS within_chain"
                + " FROM oauth2_authorization WHERE registered_client_id = ?", Boolean.class, chainExp,
            String.valueOf(clientRow))).isTrue();

        // 旧刷新令牌作废
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", firstRefresh), clientId, APP_SECRET, 400, "invalid_grant");

        // 委托链过了绝对期限：刷新被拒，授权记录被删除（不留着等状态恢复后复活）
        String liveRefresh = second.path("refresh_token").asText();
        jdbc.update("UPDATE oauth2_authorization SET attributes = jsonb_set(jsonb_set(attributes::jsonb,"
                + " '{accessmesh.chain_iat}', to_jsonb(?::text)), '{accessmesh.chain_exp}', to_jsonb(?::text))::text"
                + " WHERE refresh_token_value = ?",
            String.valueOf(System.currentTimeMillis() / 1000 - 400),
            String.valueOf(System.currentTimeMillis() / 1000 - 60), liveRefresh);
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", liveRefresh), clientId, APP_SECRET, 400, "invalid_grant");
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM oauth2_authorization WHERE registered_client_id = ?", Long.class,
            String.valueOf(clientRow))).isZero();
    }

    @Test
    @DisplayName("公开客户端凭 client_id + refresh_token 轮换；机密客户端刷新不带密钥被拒；刷新令牌不能借别的客户端身份使用")
    void publicClientRefreshesByClientId() throws Exception {
        String publicClient = newClientId();
        long publicRow = insertClient(1L, publicClient, null, "PUBLIC", "authorization_code,refresh_token",
            "openid", null, 600, 1200);
        consent(publicRow, "openid");
        Pkce pkce = Pkce.generate();
        String code = queryParam(
            redirectOf(perform(authorize(TENANT, userId, publicClient, "openid", pkce, "n", "s-public"))), "code");
        JsonTokenChain first = JsonTokenChain.of(token(path(TENANT, "token"), Map.of("grant_type", "authorization_code",
            "code", code, "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier(), "client_id", publicClient),
            null, null));
        assertThat(first.refreshToken()).as("公开客户端同样拿到刷新令牌").isNotBlank();
        long chainExp = SignedJWT.parse(first.accessToken()).getJWTClaimsSet().getLongClaim("chain_exp");

        // 刷新：没有密钥、没有 Basic 认证头，身份只凭表单里的 client_id
        Map<String, String> refresh = Map.of("grant_type", "refresh_token", "refresh_token", first.refreshToken(),
            "client_id", publicClient);
        JsonNode second = token(path(TENANT, "token"), refresh, null, null);
        assertThat(second.path("access_token").asText()).isNotEqualTo(first.accessToken());
        assertThat(SignedJWT.parse(second.path("access_token").asText()).getJWTClaimsSet().getLongClaim("chain_exp"))
            .as("刷新不延长委托链").isEqualTo(chainExp);
        assertTokenError(path(TENANT, "token"), refresh, null, null, 400, "invalid_grant");

        // 机密客户端刷新必须带密钥：只报 client_id 被拒，带上密钥同一个刷新令牌照常可用
        String confidentialClient = newClientWithConsent();
        JsonTokenChain confidential = chain(TENANT, userId, confidentialClient);
        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "refresh_token",
            "refresh_token", confidential.refreshToken(), "client_id", confidentialClient), null, null, 401, "invalid_client");
        assertThat(token(path(TENANT, "token"), Map.of("grant_type", "refresh_token",
            "refresh_token", confidential.refreshToken()), confidentialClient, APP_SECRET).path("access_token").asText())
                .isNotBlank();

        // 公开客户端的刷新令牌借机密客户端（密钥正确）的身份使用：令牌不属于它
        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "refresh_token",
            "refresh_token", second.path("refresh_token").asText()), confidentialClient, APP_SECRET, 400, "invalid_grant");

        // 公开客户端撤销自己的令牌：同样凭表单 client_id；别人的令牌不能撤，自省端点不认公开客户端
        String liveRefresh = second.path("refresh_token").asText();
        assertThat(perform(form(path(TENANT, "revoke"), Map.of("client_id", publicClient, "token", liveRefresh), null, null))
            .getStatus()).isEqualTo(200);
        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "refresh_token", "refresh_token", liveRefresh,
            "client_id", publicClient), null, null, 400, "invalid_grant");
        assertTokenError(path(TENANT, "revoke"),
            Map.of("client_id", publicClient, "token", confidential.accessToken()), null, null, 400, "invalid_client");
        assertThat(perform(form(path(TENANT, "introspect"),
            Map.of("client_id", publicClient, "token", second.path("access_token").asText()), null, null)).getStatus())
                .as("自省只对机密客户端开放").isEqualTo(401);
    }

    @Test
    @DisplayName("自省只对机密客户端开放：公开客户端在自省端点上带上 grant_type 或自己的 PKCE 证明也完成不了客户端认证")
    void publicClientCannotAuthenticateAtTheIntrospectionEndpoint() throws Exception {
        String publicClient = newClientId();
        consent(insertClient(1L, publicClient, null, "PUBLIC", "authorization_code,refresh_token",
            "openid", null, 600, 1200), "openid");
        String victim = newClientWithConsent();
        JsonTokenChain victimChain = chain(TENANT, userId, victim);
        Map<String, String> introspection = new LinkedHashMap<>();
        introspection.put("client_id", publicClient);
        introspection.put("token", victimChain.accessToken());
        String endpoint = path(TENANT, "introspect");

        assertUnauthenticated(endpoint, introspection);

        // 伪装成刷新请求：公开客户端在令牌端点上凭 client_id 刷新，这套身份在自省端点上不算数
        Map<String, String> asRefresh = new LinkedHashMap<>(introspection);
        asRefresh.put("grant_type", "refresh_token");
        assertUnauthenticated(endpoint, asRefresh);

        // 带上自己的一把有效授权码与 verifier：PKCE 证明只在令牌端点兑换授权码时算数
        Pkce pkce = Pkce.generate();
        String code = queryParam(
            redirectOf(perform(authorize(TENANT, userId, publicClient, "openid", pkce, "n", "s-introspect"))), "code");
        Map<String, String> withPkce = new LinkedHashMap<>(introspection);
        withPkce.put("grant_type", "authorization_code");
        withPkce.put("code", code);
        withPkce.put("code_verifier", pkce.verifier());
        assertUnauthenticated(endpoint, withPkce);

        // 这枚授权码没有被上面的尝试消费：回令牌端点照常兑换；机密客户端照常可以自省别人的令牌
        assertThat(JsonTokenChain.of(token(path(TENANT, "token"), Map.of("grant_type", "authorization_code",
            "code", code, "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier(), "client_id", publicClient),
            null, null)).accessToken()).isNotBlank();
        assertThat(introspect(TENANT, victim, victimChain.accessToken()).path("active").asBoolean()).isTrue();
    }

    /** 没有完成客户端认证的自省请求在授权层被拒：401、没有应答体。 */
    private void assertUnauthenticated(String endpoint, Map<String, String> params) throws Exception {
        MockHttpServletResponse response = perform(form(endpoint, params, null, null));
        assertThat(response.getStatus())
            .as("响应：%s", response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(401);
        assertProtocolResponse(response);
    }

    @Test
    @DisplayName("code_verifier 不匹配的兑换被拒但授权码不作废；别的客户端拿授权码来兑换被拒且授权码随之作废")
    void foreignClientExchangeRevokesTheCodeWhileFailedAttemptsKeepIt() throws Exception {
        String owner = newClientId();
        consent(insertClient(1L, owner, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid", null, 600, 1200), "openid");
        String outsider = newClientId();
        insertClient(1L, outsider, "other-secret", "CONFIDENTIAL", "authorization_code", "openid", null, 600, 1200);

        // 错误的 code_verifier：被拒，授权码还能用正确的 verifier 兑换
        Pkce first = Pkce.generate();
        String code = queryParam(redirectOf(perform(authorize(TENANT, userId, owner, "openid", first, "n", "s-a"))), "code");
        assertTokenError(path(TENANT, "token"), exchangeForm(code, Pkce.generate().verifier()), owner, APP_SECRET,
            400, "invalid_grant");
        assertThat(token(path(TENANT, "token"), exchangeForm(code, first.verifier()), owner, APP_SECRET)
            .path("access_token").asText()).isNotBlank();

        // 别的客户端（密钥正确）拿同租户另一枚授权码来兑换：被拒，授权码作废，原客户端也兑换不了
        Pkce second = Pkce.generate();
        String stolen = queryParam(
            redirectOf(perform(authorize(TENANT, userId, owner, "openid", second, "n", "s-b"))), "code");
        assertTokenError(path(TENANT, "token"), exchangeForm(stolen, second.verifier()), outsider, "other-secret",
            400, "invalid_grant");
        assertTokenError(path(TENANT, "token"), exchangeForm(stolen, second.verifier()), owner, APP_SECRET,
            400, "invalid_grant");
    }

    private static Map<String, String> exchangeForm(String code, String codeVerifier) {
        return Map.of("grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT_URI,
            "code_verifier", codeVerifier);
    }

    @Test
    @DisplayName("用户停用、凭据代次变化、租户会话代次变化、客户端停用之后：访问令牌立即失效，刷新被拒且链被删除")
    void stateChangesInvalidateTheChain() throws Exception {
        // 用户停用
        String disabledUserClient = newClientWithConsent();
        JsonTokenChain userChain = chain(TENANT, userId, disabledUserClient);
        jdbc.update("UPDATE sys_user SET status = 0 WHERE id = ?", userId);
        assertAccessTokenRejected(TENANT, disabledUserClient, userChain);
        assertRefreshRejected(TENANT, disabledUserClient, userChain);

        // 凭据代次变化（改密/重置密码）
        jdbc.update("UPDATE sys_user SET status = 1 WHERE id = ?", userId);
        String credentialClient = newClientWithConsent();
        JsonTokenChain credentialChain = chain(TENANT, userId, credentialClient);
        jdbc.update("UPDATE sys_user SET credential_version = credential_version + 1 WHERE id = ?", userId);
        assertAccessTokenRejected(TENANT, credentialClient, credentialChain);
        assertRefreshRejected(TENANT, credentialClient, credentialChain);

        // 租户会话代次变化（全部会话被吊销）
        long user2 = insertUser(2L);
        String tenantClient = newClientId();
        long tenantClientRow = insertClient(2L, tenantClient, APP_SECRET, "CONFIDENTIAL",
            "authorization_code,refresh_token", "openid", null, 600, 1200);
        consent(tenantClientRow, "openid");
        JsonTokenChain tenantChain = chain(TENANT_2, user2, tenantClient);
        jdbc.update("UPDATE sys_tenant SET session_epoch = 2, gate_revision = gate_revision + 1 WHERE id = 2");
        new RedisTenantGateStore(redis).publish(2L, TenantGateState.fromWire("ENABLED|2|2"));
        assertAccessTokenRejected(TENANT_2, tenantClient, tenantChain);
        assertRefreshRejected(TENANT_2, tenantClient, tenantChain);

        // 客户端停用：它签出的令牌立即失效；客户端自己也认证不了了，自省与刷新都是 invalid_client
        String clientClient = newClientWithConsent();
        JsonTokenChain clientChain = chain(TENANT, userId, clientClient);
        jdbc.update("UPDATE sys_oauth2_client SET status = 0 WHERE client_id = ?", clientClient);
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + clientChain.accessToken())).getStatus()).isEqualTo(401);
        assertTokenError(path(TENANT, "introspect"), Map.of("token", clientChain.accessToken()), clientClient,
            APP_SECRET, 401, "invalid_client");
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", clientChain.refreshToken()), clientClient,
            APP_SECRET, 401, "invalid_client");
    }

    @Test
    @DisplayName("超过 B-tree 索引项上限（约 2.7 KB）的令牌值照常落库：存 JWT 的两列不限制令牌长度")
    void oversizedTokenValuesAreStored() {
        // 客户端把范围（512 字符）与受众（512 字符）登记满、又用 4096 位密钥签名时，访问令牌约 2.75 KB
        StringBuilder value = new StringBuilder();
        for (int index = 0; index < 110; index++) {
            value.append(UUID.randomUUID().toString().replace("-", ""));
        }
        String oversized = value.toString();
        jdbc.update("""
            INSERT INTO oauth2_authorization
                (id, registered_client_id, principal_name, authorization_grant_type, attributes,
                 access_token_value, oidc_id_token_value)
            VALUES ('oversized-token-values', '7', '42', 'authorization_code', '{}', ?, ?)
            """, oversized, oversized);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization WHERE access_token_value = ?",
            Long.class, oversized)).isEqualTo(1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization WHERE oidc_id_token_value = ?",
            Long.class, oversized)).isEqualTo(1L);
    }

    // ------------------------------------------------------------------ 撤销与自省

    @Test
    @DisplayName("撤销访问令牌进黑名单：userinfo 立即 401、自省回 active=false；撤销刷新令牌后不能再刷新；乱码令牌不写黑名单")
    void revocationBlacklistsAccessTokenAndIntrospectionFollows() throws Exception {
        String clientId = newClientId();
        long clientRow = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid", null, 600, 1200);
        consent(clientRow, "openid");
        JsonTokenChain chain = chain(TENANT, userId, clientId);
        assertThat(introspect(TENANT, clientId, chain.accessToken()).path("active").asBoolean()).isTrue();

        MockHttpServletResponse revokeAccess = perform(form(path(TENANT, "revoke"),
            Map.of("token", chain.accessToken(), "token_type_hint", "access_token"), clientId, APP_SECRET));
        assertThat(revokeAccess.getStatus()).isEqualTo(200);
        String jti = SignedJWT.parse(chain.accessToken()).getJWTClaimsSet().getJWTID();
        assertThat(redis.hasKey("oauth2:blacklist:" + jti)).as("撤销即写黑名单").isTrue();
        assertThat(introspect(TENANT, clientId, chain.accessToken()).path("active").asBoolean()).isFalse();
        assertThat(perform(get(path(TENANT, "userinfo")).header("Authorization", "Bearer " + chain.accessToken())).getStatus())
            .isEqualTo(401);

        // 撤销访问令牌不牵连刷新令牌：刷新得到一套新令牌
        JsonTokenChain refreshed = JsonTokenChain.of(token(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", chain.refreshToken()), clientId, APP_SECRET));
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + refreshed.accessToken())).getStatus()).isEqualTo(200);

        // 再刷新一次：被换下的访问令牌随轮换作废；对它再发撤销是幂等的成功应答
        JsonTokenChain rotated = JsonTokenChain.of(token(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", refreshed.refreshToken()), clientId, APP_SECRET));
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + refreshed.accessToken())).getStatus()).isEqualTo(401);
        MockHttpServletResponse revokeSuperseded = perform(
            form(path(TENANT, "revoke"), Map.of("token", refreshed.accessToken()), clientId, APP_SECRET));
        assertThat(revokeSuperseded.getStatus())
            .as("响应：%s", revokeSuperseded.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);

        // 撤销刷新令牌：同一授权签出的访问令牌一并作废（RFC 6749 §6）
        MockHttpServletResponse revokeRefresh = perform(form(path(TENANT, "revoke"),
            Map.of("token", rotated.refreshToken(), "token_type_hint", "refresh_token"), clientId, APP_SECRET));
        assertThat(revokeRefresh.getStatus()).isEqualTo(200);
        assertThat(introspect(TENANT, clientId, rotated.refreshToken()).path("active").asBoolean()).isFalse();
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", rotated.refreshToken()), clientId, APP_SECRET,
            400, "invalid_grant");
        assertThat(introspect(TENANT, clientId, rotated.accessToken()).path("active").asBoolean()).isFalse();
        assertThat(perform(get(path(TENANT, "userinfo"))
            .header("Authorization", "Bearer " + rotated.accessToken())).getStatus()).isEqualTo(401);

        // 令牌只能由所属客户端撤销：别的客户端拿令牌值来撤销，端点回 invalid_client，令牌照常有效
        // （401 只用于客户端认证本身失败；认证通过之后端点自己的拒绝一律 400，状态无法判定是 503）
        String owner = newClientWithConsent();
        String outsider = newClientWithConsent();
        JsonTokenChain owned = chain(TENANT, userId, owner);
        assertTokenError(path(TENANT, "revoke"), Map.of("token", owned.accessToken()), outsider, APP_SECRET, 400,
            "invalid_client");
        assertThat(perform(get(path(TENANT, "userinfo")).header("Authorization", "Bearer " + owned.accessToken()))
            .getStatus()).as("别人的撤销请求不产生任何效果").isEqualTo(200);

        // 授权记录里已经查不到的旧访问令牌（随刷新轮换出去）同样核对归属
        JsonTokenChain ownedRotated = JsonTokenChain.of(token(path(TENANT, "token"),
            Map.of("grant_type", "refresh_token", "refresh_token", owned.refreshToken()), owner, APP_SECRET));
        assertTokenError(path(TENANT, "revoke"), Map.of("token", owned.accessToken()), outsider, APP_SECRET, 400,
            "invalid_client");
        assertThat(perform(form(path(TENANT, "revoke"), Map.of("token", ownedRotated.accessToken()), owner,
            APP_SECRET)).getStatus()).isEqualTo(200);
        assertThat(perform(form(path(TENANT, "revoke"), Map.of("token", ownedRotated.refreshToken()), owner,
            APP_SECRET)).getStatus()).isEqualTo(200);

        // 乱码或未验签的输入：按协议应答成功但不产生任何黑名单键
        String junk = "not-a-token-" + UUID.randomUUID();
        assertThat(perform(form(path(TENANT, "revoke"), Map.of("token", junk), clientId, APP_SECRET)).getStatus())
            .isEqualTo(200);
        assertThat(redis.hasKey("oauth2:blacklist:" + junk)).isFalse();
    }

    // ------------------------------------------------------------------ 限流

    @Test
    @DisplayName("客户端撤销自己的 ID 令牌：授权记录里标记失效并回 200，访问令牌与刷新令牌不受影响")
    void revokingTheIdTokenSucceeds() throws Exception {
        String clientId = newClientWithConsent();
        JsonTokenChain chain = chain(TENANT, userId, clientId);

        MockHttpServletResponse revoked = perform(form(path(TENANT, "revoke"), Map.of("token", chain.idToken()),
            clientId, APP_SECRET));

        assertThat(revoked.getStatus()).as("响应：%s", revoked.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        assertThat(jdbc.queryForObject(
            "SELECT oidc_id_token_metadata FROM oauth2_authorization WHERE refresh_token_value = ?",
            String.class, chain.refreshToken())).contains("invalidated");
        assertThat(token(path(TENANT, "token"), Map.of("grant_type", "refresh_token", "refresh_token", chain.refreshToken()),
            clientId, APP_SECRET).path("access_token").asText()).as("访问令牌与刷新令牌没有跟着失效").isNotBlank();
    }

    @Test
    @DisplayName("令牌端点按「租户加客户端」与来源 IP 两个维度限流：超限回 429 + Retry-After + 协议错误 JSON")
    void tokenEndpointIsRateLimitedPerSubjectAndPerIp() throws Exception {
        // 主体维度：同一客户端放行 16 次之后被拒（被拒的请求不占 IP 配额）
        for (int attempt = 1; attempt <= 16; attempt++) {
            MockHttpServletResponse allowed = perform(form(path(TENANT, "token"),
                Map.of("grant_type", "client_credentials"), "rate-subject", "x"));
            assertThat(allowed.getStatus()).as("第 " + attempt + " 次").isEqualTo(401);
        }
        MockHttpServletResponse limited = perform(form(path(TENANT, "token"),
            Map.of("grant_type", "client_credentials"), "rate-subject", "x"));
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
        assertThat(limited.getContentAsString(StandardCharsets.UTF_8))
            .isEqualTo("{\"error\":\"temporarily_unavailable\",\"error_description\":\"Too many requests\"}");
        assertProtocolResponse(limited);

        // IP 维度：同一来源 IP 合计放行 20 次（上面 16 次 + 这里 4 次），之后换客户端也被拒
        for (int attempt = 1; attempt <= 4; attempt++) {
            assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
                "rate-ip-b", "x")).getStatus()).as("IP 维度第 " + (16 + attempt) + " 次").isEqualTo(401);
        }
        assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            "rate-ip-b", "x")).getStatus()).isEqualTo(429);
        assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            "rate-ip-c", "x")).getStatus()).as("来源 IP 已超限：换客户端同样被拒").isEqualTo(429);
        // 被拒请求不执行客户端认证：不存在的客户端得到的是 429 而不是 401
        assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            "rate-subject", "x")).getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
        // 换一个来源 IP：主体维度仍然超限
        String originalIp = this.ip;
        this.ip = "10.183.250.250";
        assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            "rate-subject", "x")).getStatus()).isEqualTo(429);
        // Basic 头里的客户端标识写成百分号编码：认证端解码后是同一个客户端，限流不能因此另开一个主体桶
        assertThat(perform(form(path(TENANT, "token"), Map.of("grant_type", "client_credentials"),
            "rate%2Dsubject", "x")).getStatus()).as("百分号编码的客户端标识与原标识同属一个主体").isEqualTo(429);
        this.ip = originalIp;
    }

    // ------------------------------------------------------------------ 退役与未启用的授权

    @Test
    @DisplayName("password 等未提供的授权类型回 unsupported_grant_type；公开客户端必须带 PKCE 且兑换必须带 code_verifier")
    void retiredAndUnsupportedGrantsAreRejected() throws Exception {
        String clientId = newClientId();
        insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token", "openid", null, 600, 1200);
        assertTokenError(path(TENANT, "token"), Map.of("grant_type", "password", "username", "u", "password", "p"),
            clientId, APP_SECRET, 400, "unsupported_grant_type");
        assertTokenError(path(TENANT, "token"), Map.of(
            "grant_type", "urn:ietf:params:oauth:grant-type:token-exchange",
            "subject_token", "an-access-token", "subject_token_type", "urn:ietf:params:oauth:token-type:access_token"),
            clientId, APP_SECRET, 400, "unsupported_grant_type");
        assertTokenError(path(TENANT, "token"),
            Map.of("grant_type", "urn:ietf:params:oauth:grant-type:device_code", "device_code", "x"), clientId,
            APP_SECRET, 400, "unsupported_grant_type");
        Map<String, String> missing = new LinkedHashMap<>();
        missing.put("client_id", clientId);
        assertTokenError(path(TENANT, "token"), missing, clientId, APP_SECRET, 400, "invalid_request");

        // 公开客户端：授权请求不带 PKCE → 重定向回客户端并带错误；带 S256 才签发授权码
        String publicClient = newClientId();
        insertClient(1L, publicClient, null, "PUBLIC", "authorization_code", "openid", null, 600, 1200);
        MockHttpServletResponse noPkce = perform(authorize(TENANT, userId, publicClient, "openid", null, "n", "s-pkce"));
        assertThat(noPkce.getStatus()).isEqualTo(302);
        assertThat(queryParam(noPkce.getRedirectedUrl(), "error")).isEqualTo("invalid_request");
        assertThat(queryParam(noPkce.getRedirectedUrl(), "state")).isEqualTo("s-pkce");
        // plain 方式不接受
        MockHttpServletResponse plain = perform(get(path(TENANT, "authorize"))
            .queryParam("response_type", "code").queryParam("client_id", publicClient).queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("scope", "openid").queryParam("state", "s-plain").queryParam("code_challenge", "plain-verifier-plain-verifier")
            .queryParam("code_challenge_method", "plain").header("X-Test-User", String.valueOf(userId)));
        assertThat(queryParam(plain.getRedirectedUrl(), "error")).isEqualTo("invalid_request");
        // 机密客户端带挑战时同样只接受 S256
        MockHttpServletResponse confidentialPlain = perform(get(path(TENANT, "authorize"))
            .queryParam("response_type", "code").queryParam("client_id", clientId).queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("scope", "openid").queryParam("state", "s-c-plain").queryParam("code_challenge", "c-plain-plain")
            .queryParam("code_challenge_method", "plain").header("X-Test-User", String.valueOf(userId)));
        assertThat(queryParam(confidentialPlain.getRedirectedUrl(), "error"))
            .as("机密客户端的 plain 挑战").isEqualTo("invalid_request");

        Pkce pkce = Pkce.generate();
        consent(jdbc.queryForObject("SELECT id FROM sys_oauth2_client WHERE client_id = ?", Long.class, publicClient), "openid");
        String code = queryParam(
            redirectOf(perform(authorize(TENANT, userId, publicClient, "openid", pkce, "n", "s-ok"))), "code");
        // 公开客户端没有密钥：令牌端点上以 client_id 表明身份，兑换必须带 code_verifier
        Map<String, String> withoutVerifier = new LinkedHashMap<>();
        withoutVerifier.put("grant_type", "authorization_code");
        withoutVerifier.put("code", code);
        withoutVerifier.put("redirect_uri", REDIRECT_URI);
        withoutVerifier.put("client_id", publicClient);
        assertThat(perform(form(path(TENANT, "token"), withoutVerifier, null, null)).getStatus())
            .as("不带 code_verifier 的公开客户端兑换被拒").isEqualTo(401);
        withoutVerifier.put("code_verifier", pkce.verifier());
        JsonTokenChain tokens = JsonTokenChain.of(token(path(TENANT, "token"), withoutVerifier, null, null));
        assertThat(tokens.accessToken()).isNotBlank();
    }

    // ------------------------------------------------------------------ 清理与非协议路径

    @Test
    @DisplayName("过期清理只删除已经没有任何有效凭据的授权记录")
    void cleanupRemovesOnlyAuthorizationsWithoutLiveCredentials() {
        long clientRow = insertClient(1L, newClientId(), APP_SECRET, "CONFIDENTIAL",
            "authorization_code,refresh_token", "openid", null, 600, 1200);
        String prefix = "cleanup-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO oauth2_authorization (id, registered_client_id, principal_name,"
                + " authorization_grant_type, created_at, access_token_expires_at) VALUES"
                + " (?, ?, '1', 'authorization_code', now() - interval '3 hours', now() - interval '2 hours'),"
                + " (?, ?, '1', 'authorization_code', now() - interval '3 hours', NULL),"
                + " (?, ?, '1', 'authorization_code', now() - interval '3 hours', now() + interval '1 hour'),"
                + " (?, ?, '1', 'authorization_code', now(), NULL)",
            prefix + "-expired", clientRow, prefix + "-pending", clientRow,
            prefix + "-live", clientRow, prefix + "-fresh", clientRow);

        cleanup.deleteExpired();

        List<String> remaining = jdbc.queryForList(
            "SELECT id FROM oauth2_authorization WHERE id LIKE ?", String.class, prefix + "%");
        assertThat(remaining).as("凭据仍有效或刚创建的记录保留").containsExactlyInAnyOrder(prefix + "-live", prefix + "-fresh");
    }

    @Test
    @DisplayName("/api/access/** 不经过协议面：未带凭据仍由既有会话门禁以统一信封拒绝")
    void nonProtocolPathsAreNotHandledByTheProtocolChain() throws Exception {
        // 会话型端点无会话：既有门禁 401（与 SecurityMatrixIT 同形）
        MockHttpServletResponse userinfo = perform(post("/api/access/auth/userinfo"));
        assertThat(userinfo.getStatus())
            .as("响应：%s", userinfo.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(401);
        assertThat(userinfo.getHeader(HttpHeaders.WWW_AUTHENTICATE)).isNull();
        // 管理面端点无密钥直连：传输边界 403
        assertThat(perform(post("/api/access/user/page").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .getStatus()).isEqualTo(403);
        // 公开认证端点：匿名 200
        assertThat(perform(post("/api/access/auth/captcha")).getStatus()).isEqualTo(200);
    }

    // ------------------------------------------------------------------ 夹具与工具

    /** PKCE 的 verifier 与 S256 challenge。 */
    private record Pkce(String verifier, String challenge) {
        static Pkce generate() {
            String verifier = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(UUID.randomUUID().toString().replace("-", "").getBytes(StandardCharsets.US_ASCII))
                + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(UUID.randomUUID().toString().replace("-", "").getBytes(StandardCharsets.US_ASCII));
            return s256(verifier);
        }

        static Pkce s256(String verifier) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
                return new Pkce(verifier, Base64.getUrlEncoder().withoutPadding().encodeToString(digest));
            }
            catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** 一次授权码兑换得到的三枚令牌。 */
    private record JsonTokenChain(String accessToken, String refreshToken, String idToken) {
        static JsonTokenChain of(JsonNode token) {
            return new JsonTokenChain(token.path("access_token").asText(), token.path("refresh_token").asText(),
                token.path("id_token").asText());
        }
    }

    private static String path(String tenant, String endpoint) {
        return "/oauth2/" + tenant + "/" + endpoint;
    }

    private static String newClientId() {
        return "client-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 生产契约形状直插客户端行；secret 为 null 表示公开客户端。 */
    private long insertClient(long tenantId, String clientId, String secret, String clientType, String grantTypes,
                              String scopes, String audiences, int accessTokenTtl, int refreshTokenTtl) {
        jdbc.update("""
            INSERT INTO sys_oauth2_client
                (tenant_id, client_id, client_secret, client_type, client_name, grant_types,
                 redirect_uris, scopes, audiences, access_token_ttl, refresh_token_ttl, status,
                 created_at, updated_at, delete_flag)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, 0)
            """,
            tenantId, clientId, secret == null ? null : BCrypt.hashpw(secret), clientType, "client-" + clientId,
            grantTypes, REDIRECT_URI, scopes, audiences, accessTokenTtl, refreshTokenTtl,
            LocalDateTime.now(), LocalDateTime.now());
        return jdbc.queryForObject(
            "SELECT id FROM sys_oauth2_client WHERE tenant_id = ? AND client_id = ? AND delete_flag = 0",
            Long.class, tenantId, clientId);
    }

    /** 直插启用测试用户（无强制改密标记；凭据代次为默认值）。 */
    private long insertUser(long tenantId) {
        String username = "oauth2-protocol-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("""
            INSERT INTO sys_user (id, tenant_id, username, password, name, status, user_type, email,
                force_reset_pwd, created_at, updated_at, delete_flag)
            VALUES (?, ?, ?, ?, ?, 1, 1, ?, false, ?, ?, 0)
            """,
            System.nanoTime(), tenantId, username, OAuth2CredentialFixtures.PASSWORD_HASH, USER_NAME,
            username + "@example.com", LocalDateTime.now(), LocalDateTime.now());
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE tenant_id = ? AND username = ? AND delete_flag = 0",
            Long.class, tenantId, username);
    }

    /**
     * 预置用户对客户端已同意的范围（逗号分隔）。框架把同意的范围存成带 {@code SCOPE_} 前缀的权限
     * （{@code oauth2_authorization_consent.authorities} 是框架的内部格式，只有框架读写）。
     */
    private void consent(long clientRow, String scopes) {
        String authorities = Arrays.stream(scopes.split(",")).map(scope -> "SCOPE_" + scope)
            .collect(Collectors.joining(","));
        jdbc.update("INSERT INTO oauth2_authorization_consent (registered_client_id, principal_name, authorities)"
                + " VALUES (?, ?, ?) ON CONFLICT DO NOTHING", clientRow, String.valueOf(userId), authorities);
    }

    private String newClientWithConsent() {
        String clientId = newClientId();
        long row = insertClient(1L, clientId, APP_SECRET, "CONFIDENTIAL", "authorization_code,refresh_token",
            "openid", null, 600, 1200);
        consent(row, "openid");
        return clientId;
    }

    /** 走一遍授权码流程取得令牌（客户端已预置同意）。 */
    private JsonTokenChain chain(String tenant, long user, String clientId) throws Exception {
        Pkce pkce = Pkce.generate();
        String code = queryParam(redirectOf(perform(authorize(tenant, user, clientId, "openid", pkce, "n", "s"))),
            "code");
        return JsonTokenChain.of(token(path(tenant, "token"), Map.of("grant_type", "authorization_code", "code", code,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, APP_SECRET));
    }

    private JsonNode exchange(String tenant, long user, String clientId, String secret, String scope) throws Exception {
        Pkce pkce = Pkce.generate();
        String code = queryParam(
            redirectOf(perform(authorize(tenant, user, clientId, scope, pkce, "n", "s"))), "code");
        return token(path(tenant, "token"), Map.of("grant_type", "authorization_code", "code", code,
            "redirect_uri", REDIRECT_URI, "code_verifier", pkce.verifier()), clientId, secret);
    }

    /** 断言访问令牌已失效：userinfo 401、自省 active=false。 */
    private void assertAccessTokenRejected(String tenant, String clientId, JsonTokenChain chain) throws Exception {
        assertThat(perform(get(path(tenant, "userinfo")).header("Authorization", "Bearer " + chain.accessToken()))
            .getStatus()).as("userinfo").isEqualTo(401);
        assertThat(introspect(tenant, clientId, chain.accessToken()).path("active").asBoolean())
            .as("自省").isFalse();
    }

    /** 断言刷新被拒且授权记录已删除。 */
    private void assertRefreshRejected(String tenant, String clientId, JsonTokenChain chain) throws Exception {
        assertTokenError(path(tenant, "token"), Map.of("grant_type", "refresh_token", "refresh_token", chain.refreshToken()),
            clientId, APP_SECRET, 400, "invalid_grant");
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM oauth2_authorization WHERE refresh_token_value = ?", Long.class, chain.refreshToken()))
            .as("失效的链不留在库里").isZero();
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Forwarded-For", this.ip)).andReturn().getResponse();
    }

    /** 协议响应必须禁止缓存，且协议面不创建会话。 */
    private static void assertProtocolResponse(MockHttpServletResponse response) {
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL))
            .as("Cache-Control，实际响应头：%s", headerNames(response)).contains("no-store");
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).as("协议面不创建会话").isNull();
    }

    /** 授权端点成功时应答重定向；不是重定向时把状态与响应体带进失败信息。 */
    private static String redirectOf(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus())
            .as("授权端点应重定向，响应体：%s", response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(302);
        assertProtocolResponse(response);
        return response.getRedirectedUrl();
    }

    /** 授权端点的 GET（已登录用户），pkce 为 null 时不带挑战参数。 */
    private static MockHttpServletRequestBuilder authorize(String tenant, long user, String clientId, String scope,
                                                           Pkce pkce, String nonce, String state) {
        return authorizationRequest(tenant, clientId, scope, pkce, nonce, state)
            .header("X-Test-User", String.valueOf(user));
    }

    /** 授权端点的 GET，不带任何用户身份。 */
    private static MockHttpServletRequestBuilder authorizationRequest(String tenant, String clientId, String scope,
                                                                      Pkce pkce, String nonce, String state) {
        MockHttpServletRequestBuilder request = get(path(tenant, "authorize"))
            .queryParam("response_type", "code").queryParam("client_id", clientId).queryParam("redirect_uri", REDIRECT_URI)
            .queryParam("scope", scope).queryParam("state", state).queryParam("nonce", nonce);
        if (pkce != null) {
            request.queryParam("code_challenge", pkce.challenge()).queryParam("code_challenge_method", "S256");
        }
        return request;
    }

    /** 同意页提交同意：授权端点的 POST，带 client_id、state 与同意的范围（openid 自动通过）。 */
    private MockHttpServletRequestBuilder consentSubmit(String clientId, String state) {
        return post(path(TENANT, "authorize"))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .param("client_id", clientId)
            .param("state", state)
            .param("scope", "profile")
            .header("X-Test-User", String.valueOf(userId));
    }

    /** 令牌、自省、撤销端点的表单请求；clientId 非 null 时带 Basic 客户端认证。 */
    private static MockHttpServletRequestBuilder form(String target, Map<String, String> params,
                                                      String clientId, String secret) {
        MockHttpServletRequestBuilder request = post(target)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED);
        params.forEach(request::param);
        if (clientId != null) {
            request.header("Authorization", basic(clientId, secret));
        }
        return request;
    }

    private JsonNode token(String target, Map<String, String> params, String clientId, String secret) throws Exception {
        MockHttpServletResponse response = perform(form(target, params, clientId, secret));
        assertThat(response.getStatus()).as("令牌端点响应：%s", response.getContentAsString(StandardCharsets.UTF_8))
            .isEqualTo(200);
        assertProtocolResponse(response);
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertTokenError(String target, Map<String, String> params, String clientId, String secret,
                                  int status, String error) throws Exception {
        assertTokenError(perform(form(target, params, clientId, secret)), status, error);
    }

    private void assertTokenError(MockHttpServletResponse response, int status, String error) throws Exception {
        assertThat(response.getStatus()).as("响应：%s", response.getContentAsString(StandardCharsets.UTF_8))
            .isEqualTo(status);
        assertThat(JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8)).path("error").asText())
            .as("错误码，响应：%s", response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(error);
        assertProtocolResponse(response);
    }

    private JsonNode introspect(String tenant, String clientId, String token) throws Exception {
        MockHttpServletResponse response = perform(
            form(path(tenant, "introspect"), Map.of("token", token), clientId, APP_SECRET));
        assertThat(response.getStatus()).isEqualTo(200);
        return JSON.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    /** 并发执行同一个请求，汇总各 HTTP 状态的出现次数。 */
    private Map<Integer, Integer> race(int attempts, IntFunction<MockHttpServletRequestBuilder> request)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int index = 0; index < attempts; index++) {
            int attemptIndex = index;
            Callable<Integer> attempt = () -> {
                start.await(30, TimeUnit.SECONDS);
                return mvc.perform(request.apply(attemptIndex).header("X-Forwarded-For", this.ip))
                    .andReturn().getResponse().getStatus();
            };
            futures.add(pool.submit(attempt));
        }
        start.countDown();
        Map<Integer, Integer> statuses = new LinkedHashMap<>();
        try {
            for (Future<Integer> future : futures) {
                statuses.merge(future.get(60, TimeUnit.SECONDS), 1, Integer::sum);
            }
        }
        finally {
            pool.shutdownNow();
        }
        return statuses;
    }

    private RSAPublicKey publicKeyOf(String kid) throws Exception {
        MockHttpServletResponse jwks = perform(get(path(TENANT, "jwks")));
        return JWKSet.parse(jwks.getContentAsString(StandardCharsets.UTF_8)).getKeyByKeyId(kid)
            .toRSAKey().toRSAPublicKey();
    }

    private int countAuthorizations() {
        return jdbc.queryForObject("SELECT count(*) FROM oauth2_authorization", Integer.class);
    }

    private static String jtiOf(String accessToken) throws Exception {
        return SignedJWT.parse(accessToken).getJWTClaimsSet().getJWTID();
    }

    /**
     * 等到本库有 {@code count} 个会话在等锁（轮询到条件成立，上限 10 秒）。每次用池里的新连接查：持锁的事务里
     * 看到的会话清单停在第一次查询的时候，之后建立的会话不会出现。
     */
    private void awaitLockWaiters(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        List<Map<String, Object>> sessions = List.of();
        do {
            sessions = jdbc.queryForList("SELECT pid, state, wait_event_type, wait_event, left(query, 60) AS statement"
                    + " FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid()"
                    + " ORDER BY pid");
            if (sessions.stream().filter(session -> "Lock".equals(session.get("wait_event_type"))).count() >= count) {
                return;
            }
            Thread.sleep(20);
        }
        while (System.nanoTime() < deadline);
        throw new AssertionError("等锁的会话没有达到 " + count + " 个，各会话：" + sessions);
    }

    /** 重定向地址里的查询参数（已解码）；没有时返回 null。 */
    private static String queryParam(String url, String name) {
        List<String> values = UriComponentsBuilder.fromUriString(url).build().getQueryParams().get(name);
        return values == null || values.isEmpty() ? null : URLDecoder.decode(values.get(0), StandardCharsets.UTF_8);
    }

    /** 记下进入过滤器链的请求，供断言协议面的处理过程。 */
    private static RequestPostProcessor capture(AtomicReference<MockHttpServletRequest> seen) {
        return request -> {
            seen.set(request);
            return request;
        };
    }

    /** MockMvc 不会替容器写会话 Cookie：协议面有没有创建会话只能从请求本身看。 */
    private static void assertNoSession(MockHttpServletRequest request, String step) {
        assertThat(request.getSession(false)).as(step + "不得创建 Servlet 会话").isNull();
    }

    private static String basic(String clientId, String secret) {
        return "Basic " + Base64.getEncoder()
            .encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    private static List<String> headerNames(MockHttpServletResponse response) {
        return response.getHeaderNames().stream().map(name -> name + "=" + response.getHeader(name)).toList();
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }
}
