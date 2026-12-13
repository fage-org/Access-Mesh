package cn.ac.fage.accessmesh.gateway.filter;

import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import cn.ac.fage.accessmesh.gateway.support.TestSigningKeys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Presentation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 签名增强过滤器回归锁（T-ACCESS-180）。
 * <p>
 * 网关签发的凭证必须能被「只持公钥、按本次请求事实重建签名域」的下游验签通过，且只对这一次请求有效：
 * 绑定目标服务（路由元数据）、HTTP 方法、规范化路径与网关观测的客户端 IP；伪造的签名头被覆盖；
 * 白名单与无身份的请求不签发；密钥配置缺失或非法时构造即失败。
 * </p>
 */
class SignatureEnrichFilterTest {

    private static final String PEER_IP = "10.0.0.9";
    private static final Duration TIME_TO_LIVE = Duration.ofSeconds(60);

    private final TestSigningKeys keys = TestSigningKeys.generate();
    private final Instant now = Instant.now();
    private final AtomicReference<HttpHeaders> downstream = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        downstream.set(exchange.getRequest().getHeaders());
        return Mono.empty();
    };
    private SignatureEnrichFilter filter;

    @BeforeEach
    void setUp() {
        filter = new SignatureEnrichFilter(keys.gatewayProperties(TIME_TO_LIVE));
        downstream.set(null);
    }

    /**
     * 已认证的租户用户请求：身份属性齐全、对端地址固定，命中给定路由。
     *
     * @param routeId     路由 ID
     * @param serviceCode 路由元数据 serviceCode；传 null 表示路由未声明
     */
    private static MockServerWebExchange authenticatedExchange(HttpMethod method, String rawPath, String routeId,
                                                               String serviceCode) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.method(method, URI.create("http://localhost" + rawPath))
                .remoteAddress(new InetSocketAddress(PEER_IP, 40000)).build());
        exchange.getAttributes().put("userId", 100L);
        exchange.getAttributes().put("tenantId", 1L);
        exchange.getAttributes().put("subjectTypeCode", "LOCAL_USER");
        exchange.getAttributes().put("requestId", "req-1");
        Route.AsyncBuilder route = Route.async().id(routeId).uri("lb://" + routeId).predicate(exchange0 -> true);
        if (serviceCode != null) {
            route.metadata("serviceCode", serviceCode);
        }
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route.build());
        return exchange;
    }

    private static MockServerWebExchange accessExchange(HttpMethod method, String rawPath) {
        return authenticatedExchange(method, rawPath, "access-service", "access-service");
    }

    /** 下游验签侧看到的凭据：身份头原值 + 本次请求事实（客户端 IP 取网关重建的 XFF）。 */
    private Presentation credentialSeenBy(String httpMethod, String rawPath, String clientIp) {
        HttpHeaders signed = downstream.get();
        return new Presentation("1", "100", "LOCAL_USER", signed.getFirst(GatewayIdentityCredential.HEADER_KEY_ID),
            signed.getFirst(GatewayIdentityCredential.HEADER_EXPIRES_AT),
            signed.getFirst(GatewayIdentityCredential.HEADER_SIGNATURE), httpMethod, rawPath, clientIp);
    }

    private Outcome verifyAt(String targetService, String httpMethod, String rawPath, String clientIp) {
        return new GatewayIdentityVerifier(keys.publicKeyMap(), targetService, 300, Clock.systemUTC())
            .verify(credentialSeenBy(httpMethod, rawPath, clientIp));
    }

    @Test
    @DisplayName("签发三枚签名头（签名、过期时刻、密钥标识），下游只凭公钥验签通过")
    void shouldIssueVerifiableCredential_whenRequestIsAuthenticated() {
        filter.filter(accessExchange(HttpMethod.POST, "/api/access/user/list"), chain).block();

        HttpHeaders signed = downstream.get();
        assertThat(signed.getFirst(GatewayIdentityCredential.HEADER_SIGNATURE)).hasSize(86).matches("[A-Za-z0-9_-]+");
        assertThat(signed.getFirst(GatewayIdentityCredential.HEADER_KEY_ID)).isEqualTo(keys.keyId);
        assertThat(signed.getOrEmpty(GatewayIdentityCredential.HEADER_SIGNATURE)).hasSize(1);
        assertThat(Long.parseLong(signed.getFirst(GatewayIdentityCredential.HEADER_EXPIRES_AT)))
            .isBetween(now.plus(TIME_TO_LIVE).getEpochSecond(), now.plus(TIME_TO_LIVE).getEpochSecond() + 1);
        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", PEER_IP)).isEqualTo(Outcome.ACCEPTED);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
        "/api/access/user/list", "/api/access/user/list;x=1", "/api/access//user/list",
        "/api/access/user/./list", "/api/access/user/list/", "/api/access/user/li%73t"})
    @DisplayName("原始路径的各种写法：下游按它收到的原始路径各自规范化后验签通过")
    void shouldBindNormalizedPath_whenRawPathHasEquivalentSpellings(String rawPath) {
        filter.filter(accessExchange(HttpMethod.POST, rawPath), chain).block();

        assertThat(verifyAt("access-service", "POST", rawPath, PEER_IP)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    @DisplayName("签名域绑定目标服务、方法、路径与客户端 IP：凭据换到别的请求上即验签失败")
    void shouldBindCredentialToThisRequest_whenReplayed() {
        filter.filter(accessExchange(HttpMethod.POST, "/api/access/user/list;a=1"), chain).block();

        assertThat(verifyAt("example-service", "POST", "/api/access/user/list;a=1", PEER_IP))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
        assertThat(verifyAt("access-service", "DELETE", "/api/access/user/list;a=1", PEER_IP))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
        assertThat(verifyAt("access-service", "POST", "/api/access/user/delete;a=1", PEER_IP))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
        assertThat(verifyAt("access-service", "POST", "/api/access/user/list;a=1", "203.0.113.7"))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("客户端 IP 取网关观测的对端地址，不读请求头：伪造 X-Forwarded-For 不进入签名域")
    void shouldBindPeerAddressNotForwardedHeader_whenClientIpIsSigned() {
        MockServerWebExchange plain = accessExchange(HttpMethod.POST, "/api/access/user/list");
        ServerWebExchange exchange = plain.mutate().request(plain.getRequest().mutate()
            .header("X-Forwarded-For", "203.0.113.7").build()).build();

        filter.filter(exchange, chain).block();

        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", PEER_IP)).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", "203.0.113.7"))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("对端地址不可得：客户端 IP 以空串占位参与签名")
    void shouldSignEmptyClientIp_whenPeerAddressUnavailable() {
        MockServerWebExchange withPeer = accessExchange(HttpMethod.POST, "/api/access/user/list");
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.method(HttpMethod.POST,
            URI.create("http://localhost/api/access/user/list")).build());
        exchange.getAttributes().putAll(withPeer.getAttributes());

        filter.filter(exchange, chain).block();

        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", "")).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", PEER_IP))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("外部伪造的签名、过期时刻、密钥标识头（含大小写变体）被网关签发的值覆盖为单值")
    void shouldOverwriteForgedSignatureHeaders_whenRequestCarriesThem() {
        MockServerWebExchange plain = accessExchange(HttpMethod.POST, "/api/access/user/list");
        ServerWebExchange exchange = plain.mutate().request(plain.getRequest().mutate()
            .header("X-User-Signature", "forged-signature")
            .header("x-signature-key-id", "forged-kid")
            .header("X-Signature-Expires-At", "9999999999").build()).build();
        assertThat(exchange.getRequest().getHeaders().getFirst("x-signature-key-id")).isEqualTo("forged-kid");

        filter.filter(exchange, chain).block();

        HttpHeaders signed = downstream.get();
        assertThat(signed.getOrEmpty(GatewayIdentityCredential.HEADER_SIGNATURE)).hasSize(1)
            .first().asString().hasSize(86).isNotEqualTo("forged-signature");
        assertThat(signed.getOrEmpty(GatewayIdentityCredential.HEADER_KEY_ID)).containsExactly(keys.keyId);
        assertThat(signed.getOrEmpty(GatewayIdentityCredential.HEADER_EXPIRES_AT)).hasSize(1)
            .first().isNotEqualTo("9999999999");
        assertThat(verifyAt("access-service", "POST", "/api/access/user/list", PEER_IP)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    @DisplayName("白名单请求不签发")
    void shouldNotSign_whenRequestIsWhitelisted() {
        MockServerWebExchange exchange = accessExchange(HttpMethod.POST, "/api/access/user/list");
        exchange.getAttributes().put("skipAuth", true);

        filter.filter(exchange, chain).block();

        assertThat(signatureHeadersIn(downstream.get())).isEmpty();
    }

    @Test
    @DisplayName("无用户身份的请求不签发")
    void shouldNotSign_whenRequestHasNoUserIdentity() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
            MockServerHttpRequest.post("/api/access/auth/userinfo").build());

        filter.filter(exchange, chain).block();

        assertThat(signatureHeadersIn(downstream.get())).isEmpty();
    }

    @Test
    @DisplayName("路由未声明或空白 serviceCode 时以路由 ID 为目标服务")
    void shouldUseRouteIdAsTargetService_whenMetadataIsMissingOrBlank() {
        filter.filter(authenticatedExchange(HttpMethod.POST, "/api/example/demo/hello", "example-service", null), chain)
            .block();

        assertThat(verifyAt("example-service", "POST", "/api/example/demo/hello", PEER_IP)).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifyAt("access-service", "POST", "/api/example/demo/hello", PEER_IP))
            .isEqualTo(Outcome.INVALID_SIGNATURE);

        downstream.set(null);
        filter.filter(authenticatedExchange(HttpMethod.POST, "/api/example/demo/hello", "example-service", "   "), chain)
            .block();

        assertThat(verifyAt("example-service", "POST", "/api/example/demo/hello", PEER_IP)).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    @DisplayName("过滤器顺序 -35：在身份头注入(-50)与内部密钥注入(-40)之后")
    void orderFollowsIdentityHeaderInjection() {
        assertThat(filter.getOrder()).isEqualTo(-35);
        assertThat(filter.getOrder()).isGreaterThan(-50).isGreaterThan(-40);
    }

    @Test
    @DisplayName("密钥标识或私钥缺失、非法：构造即失败（启动 fail-fast）")
    void shouldFailFast_whenSigningKeyIsMissingOrInvalid() {
        assertThatThrownBy(() -> new SignatureEnrichFilter(new GatewayProperties()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SignatureEnrichFilter(propertiesWith("bad kid", keys.privateKey())))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SignatureEnrichFilter(propertiesWith(keys.keyId, Base64.getEncoder().encodeToString(keys.publicKey().getEncoded()))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SignatureEnrichFilter(propertiesWith(keys.keyId, "not-a-key")))
            .isInstanceOf(IllegalArgumentException.class);
        for (Duration invalidTtl : List.of(Duration.ofMillis(500),
            Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS),
            Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS + 60))) {
            assertThatThrownBy(() -> new SignatureEnrichFilter(keys.gatewayProperties(invalidTtl)))
                .as("time-to-live=%s", invalidTtl)
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new SignatureEnrichFilter(keys.gatewayProperties(Duration.ofSeconds(1)))).isNotNull();
        assertThat(new SignatureEnrichFilter(
            keys.gatewayProperties(Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS - 1))))
            .isNotNull();
    }

    @Test
    @DisplayName("上下文启动：未配置签名密钥即启动失败；配置齐全时装配成功")
    void shouldFailContextStartup_whenSigningKeyIsNotConfigured() {
        new ApplicationContextRunner()
            .withBean(GatewayProperties.class)
            .withUserConfiguration(SignatureEnrichFilter.class)
            .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
            .withBean(GatewayProperties.class, () -> keys.gatewayProperties(TIME_TO_LIVE))
            .withUserConfiguration(SignatureEnrichFilter.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(SignatureEnrichFilter.class);
            });
    }

    @Test
    @DisplayName("已认证请求缺主体类型：不签发语义不明的凭证，直接失败")
    void shouldFail_whenIdentityLacksSubjectType() {
        MockServerWebExchange exchange = accessExchange(HttpMethod.POST, "/api/access/user/list");
        exchange.getAttributes().remove("subjectTypeCode");

        assertThatThrownBy(() -> filter.filter(exchange, chain).block()).isInstanceOf(IllegalStateException.class);
        assertThat(downstream.get()).as("签发失败时不得进入下游").isNull();
    }

    private static List<String> signatureHeadersIn(HttpHeaders headers) {
        if (headers == null || headers.isEmpty()) {
            return List.of();
        }
        return headers.asMultiValueMap().keySet().stream().filter(name -> name.equalsIgnoreCase("X-User-Signature")
            || name.equalsIgnoreCase("X-Signature-Expires-At") || name.equalsIgnoreCase("X-Signature-Key-Id")).toList();
    }

    private static GatewayProperties propertiesWith(String keyId, String privateKey) {
        GatewayProperties properties = new GatewayProperties();
        properties.getSignature().setActiveKid(keyId);
        properties.getSignature().setPrivateKey(privateKey);
        return properties;
    }
}
