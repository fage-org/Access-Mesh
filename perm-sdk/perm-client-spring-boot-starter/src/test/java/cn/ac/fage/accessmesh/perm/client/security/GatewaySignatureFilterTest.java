package cn.ac.fage.accessmesh.perm.client.security;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cn.ac.fage.accessmesh.perm.client.enums.PermClientErrorCode;
import cn.ac.fage.accessmesh.perm.client.support.TestSigningKeys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner.Issued;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * GatewaySignatureFilter 单元测试：验签结论到过滤器行为的映射 + 配置可锁定。
 * <p>
 * 可接受的有效期上限是协议常量（{@link GatewayIdentityCredential#MAX_TIME_TO_LIVE_SECONDS}，300 秒），
 * 不提供配置：「上限之内放行、超过上限拒绝」一对用例锁住适配层交给验签器的就是这个常量。
 * 签名域编码、密钥解析、有效期判定由 perm-common 的 GatewayIdentityVerifierTest 锁定，这里只覆盖适配层。
 * </p>
 */
class GatewaySignatureFilterTest {

    private static final TestSigningKeys KEYS = TestSigningKeys.generate();
    private static final String KID = KEYS.keyId;
    private static final String PUBLIC_KEYS = KEYS.publicKeys();
    private static final String TARGET_SERVICE = TestSigningKeys.TARGET_SERVICE;
    private static final String PATH = "/api/example/demo/hello";

    private final ObjectMapper json = JsonMapper.builder().configureForJackson2().build();
    private final FilterChain chain = mock(FilterChain.class);
    private final GatewaySignatureFilter filter =
        new GatewaySignatureFilter(PUBLIC_KEYS, TARGET_SERVICE, json);

    @Test
    @DisplayName("未配置公钥 fail-closed：凭据本身有效也拒绝 30003，不进入过滤器链")
    void shouldFailClosed_whenPublicKeysAreNotConfigured() throws Exception {
        GatewaySignatureFilter unconfigured =
            new GatewaySignatureFilter("", TARGET_SERVICE, json);
        MockHttpServletResponse response = new MockHttpServletResponse();

        unconfigured.doFilter(signedRequest("POST", PATH), response, chain);

        assertRejected(response);
    }

    @Test
    @DisplayName("无身份头 → 不属本过滤器职责，直接放行（未配置公钥时也一样）")
    void shouldPassThrough_whenNoIdentityHeader() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", PATH);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new GatewaySignatureFilter("", "", json).doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("有效凭证（到期在 60 秒后） → 放行")
    void shouldPass_whenCredentialMatchesRequest() throws Exception {
        MockHttpServletRequest request = signedRequest("POST", PATH);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/api/example/demo;a=1/hello", "/api/example//demo/hello"})
    @DisplayName("路径变体：Gateway 按规范化路径签发，下游请求 URI 带矩阵参数 / 重复斜杠 → 放行")
    void shouldPass_whenRawPathIsVariantOfNormalizedPath(String rawPath) throws Exception {
        MockHttpServletRequest request =
            carrying(new MockHttpServletRequest("POST", rawPath), issuedNow("POST", PATH));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("凭证过期（签发于 120 秒前、有效期 60 秒） → 拒绝 30003")
    void shouldReject_whenCredentialExpired() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(carrying(new MockHttpServletRequest("POST", PATH),
            issuedAt(Duration.ofSeconds(60), Instant.now().minusSeconds(120))), response, chain);

        assertRejected(response);
    }

    @Test
    @DisplayName("有效期在上限之内（到期在上限前 30 秒，上限 300 秒） → 放行")
    void shouldPass_whenCredentialLifetimeIsInsideProtocolMaximum() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(carrying(new MockHttpServletRequest("POST", PATH),
            issuedAt(Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS - 30), Instant.now())),
            response, chain);

        verify(chain).doFilter(any(), any());
    }

    @Test
    @DisplayName("有效期超上限（到期在上限后 60 秒，上限 300 秒） → 拒绝 30003")
    void shouldReject_whenCredentialLifetimeExceedsProtocolMaximum() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(carrying(new MockHttpServletRequest("POST", PATH),
            issuedAt(Duration.ofSeconds(GatewayIdentityCredential.MAX_TIME_TO_LIVE_SECONDS + 60), Instant.now())),
            response, chain);

        assertRejected(response);
    }

    @Test
    @DisplayName("凭据被挪到另一条路径 → 拒绝 30003")
    void shouldReject_whenCredentialIsReplayedOntoAnotherPath() throws Exception {
        MockHttpServletRequest request = carrying(
            new MockHttpServletRequest("POST", "/api/example/report/export"), issuedNow("POST", PATH));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertRejected(response);
    }

    @Test
    @DisplayName("密钥标识未登记 / 他人私钥沿用已登记的标识签发 → 拒绝 30003")
    void shouldReject_whenCredentialIsNotIssuedByARegisteredKey() throws Exception {
        PrivateKey foreignKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();

        MockHttpServletResponse unknownKeyId = new MockHttpServletResponse();
        filter.doFilter(carrying(new MockHttpServletRequest("POST", PATH),
            issue("another-kid", KEYS.privateKey(), "POST", PATH)), unknownKeyId, chain);
        assertRejected(unknownKeyId);

        MockHttpServletResponse signedByForeignKey = new MockHttpServletResponse();
        filter.doFilter(carrying(new MockHttpServletRequest("POST", PATH),
            issue(KID, foreignKey, "POST", PATH)), signedByForeignKey, chain);
        assertRejected(signedByForeignKey);
    }

    @Test
    @DisplayName("携带身份头但凭证不全（仅 X-User-Id / 仅 X-Tenant-Id / 缺签名头） → 拒绝 30003")
    void shouldReject_whenIdentityHeadersArriveWithoutCompleteCredential() throws Exception {
        String[][] headerSets = {
            {GatewayIdentityCredential.HEADER_USER_ID, "42"},
            {GatewayIdentityCredential.HEADER_TENANT_ID, "1"},
            {GatewayIdentityCredential.HEADER_USER_ID, "42", GatewayIdentityCredential.HEADER_TENANT_ID, "1",
                GatewayIdentityCredential.HEADER_SUBJECT_TYPE, "LOCAL_USER",
                GatewayIdentityCredential.HEADER_KEY_ID, KID,
                GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(Instant.now().getEpochSecond() + 60)}
        };
        for (String[] headers : headerSets) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", PATH);
            for (int index = 0; index < headers.length; index += 2) {
                request.addHeader(headers[index], headers[index + 1]);
            }
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, chain);

            assertRejected(response);
        }
    }

    @Test
    @DisplayName("已配置公钥但缺本服务标识 → 构造即失败")
    void shouldFailToConstruct_whenPublicKeysAreConfiguredWithoutTargetService() {
        assertThatThrownBy(() -> new GatewaySignatureFilter(PUBLIC_KEYS, "", json))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("perm.client.signature.target-service");
    }

    @Test
    @DisplayName("公钥清单语法错误（条目损坏、标识重复） → 构造即失败")
    void shouldFailToConstruct_whenPublicKeyListIsMalformed() {
        assertThatThrownBy(() -> new GatewaySignatureFilter(
            "kid1=not-base64!!", TARGET_SERVICE, json))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewaySignatureFilter(
            PUBLIC_KEYS + "," + PUBLIC_KEYS, TARGET_SERVICE, json))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("拒绝日志里的身份头值与请求路径由请求方控制：超长时截断后再写入")
    void shouldTruncateRequesterControlledValues_whenLoggingRejection() throws Exception {
        String longUserId = "9".repeat(600);
        String longPath = PATH + "/" + "a".repeat(600);
        MockHttpServletRequest request =
            carrying(new MockHttpServletRequest("POST", longPath), issuedNow("POST", PATH));
        request.removeHeader(GatewayIdentityCredential.HEADER_USER_ID);
        request.addHeader(GatewayIdentityCredential.HEADER_USER_ID, longUserId);
        Logger logger = (Logger) LoggerFactory.getLogger(GatewaySignatureFilter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        try {
            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertThat(appender.list).singleElement().satisfies(event -> {
                String line = event.getFormattedMessage();
                String loggedPath = longPath.substring(0, 512);
                assertThat(line).contains("userId=" + longUserId.substring(0, 128) + "，");
                assertThat(line).doesNotContain("9".repeat(129));
                assertThat(line).contains(loggedPath);
                assertThat(line).doesNotContain(loggedPath + "a");
            });
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(null);
        }
    }
    /** 拒绝形态：不进入过滤器链；HTTP 200 + JSON 信封 code=30003。 */
    private void assertRejected(MockHttpServletResponse response) throws Exception {
        verify(chain, never()).doFilter(any(), any());
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/json");
        JsonNode envelope = json.readTree(response.getContentAsString());
        assertThat(envelope.path("code").asInt()).isEqualTo(PermClientErrorCode.SIGNATURE_INVALID.getCode());
        assertThat(envelope.path("code").asInt()).isEqualTo(30003);
    }

    /** 发往指定方法与路径的请求，带一份按同一方法与路径签发的有效凭据。 */
    private static MockHttpServletRequest signedRequest(String method, String path) {
        return carrying(new MockHttpServletRequest(method, path), issuedNow(method, path));
    }

    /** 登记密钥、当前时刻签发、有效期 60 秒、客户端 IP 空串占位。 */
    private static Issued issuedNow(String method, String path) {
        return issue(KID, KEYS.privateKey(), method, path);
    }

    /** 登记密钥签发 POST PATH，指定有效期与签发时刻。 */
    private static Issued issuedAt(Duration timeToLive, Instant signedAt) {
        return new GatewayIdentitySigner(KID, KEYS.privateKey(), timeToLive, Clock.fixed(signedAt, ZoneOffset.UTC))
            .issue("1", "42", "LOCAL_USER", TARGET_SERVICE, "POST", RequestPathUtil.normalizedPath(PATH), "");
    }

    private static Issued issue(String keyId, PrivateKey privateKey, String method, String path) {
        return new GatewayIdentitySigner(keyId, privateKey, Duration.ofSeconds(60), Clock.systemUTC())
            .issue("1", "42", "LOCAL_USER", TARGET_SERVICE, method, RequestPathUtil.normalizedPath(path), "");
    }

    /** 把凭据连同身份头写入请求。 */
    private static MockHttpServletRequest carrying(MockHttpServletRequest request, Issued issued) {
        request.addHeader(GatewayIdentityCredential.HEADER_USER_ID, "42");
        request.addHeader(GatewayIdentityCredential.HEADER_TENANT_ID, "1");
        request.addHeader(GatewayIdentityCredential.HEADER_SUBJECT_TYPE, "LOCAL_USER");
        request.addHeader(GatewayIdentityCredential.HEADER_KEY_ID, issued.keyId());
        request.addHeader(GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(issued.expiresAt()));
        request.addHeader(GatewayIdentityCredential.HEADER_SIGNATURE, issued.signature());
        return request;
    }
}
