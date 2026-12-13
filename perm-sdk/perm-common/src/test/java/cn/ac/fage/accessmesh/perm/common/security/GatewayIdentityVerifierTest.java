package cn.ac.fage.accessmesh.perm.common.security;

import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential.Claims;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner.Issued;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Presentation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 网关内部身份凭证签发与验签规则锁（T-ACCESS-180）。
 *
 * <p>签发侧用私钥、验签侧只用公钥。这里锁定：凭据只对签发时的那一个请求有效——八元组任一字段被改动、
 * 换目标服务、过期、有效期超上限、密钥标识未登记、私钥不在清单内，全部拒绝且原因可辨；
 * 多密钥标识并存时新旧凭据都接受，撤销旧标识后旧凭据立即失效。</p>
 */
class GatewayIdentityVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-13T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String TENANT = "1";
    private static final String USER = "100";
    private static final String SUBJECT = "LOCAL_USER";
    private static final String SERVICE = "access-service";
    private static final String METHOD = "POST";
    private static final String RAW_PATH = "/api/access/user/list";
    private static final String CLIENT_IP = "10.9.8.7";
    private static final long MAX_TIME_TO_LIVE = 300;
    private static final Duration TIME_TO_LIVE = Duration.ofSeconds(60);

    private final KeyPair current = keyPair("Ed25519");
    private final KeyPair next = keyPair("Ed25519");

    static Stream<Arguments> equivalentSpellings() {
        return Stream.of(
            Arguments.of("/api/access/user/list"),
            Arguments.of("/api/access/user/list/"),
            Arguments.of("/api/access//user//list"),
            Arguments.of("/api/access/user/./list"),
            Arguments.of("/api/access/user/list;x=1"),
            Arguments.of("/api/access/user;a=1/list;b=2"),
            Arguments.of("/api/access/user/li%73t"),
            Arguments.of("/api/access/user/%6Cist"),
            Arguments.of("//api/access/user/list"));
    }

    /** 对有效凭据的逐字段改动；每行是一个「把凭据挪作他用」的变体：字段名与新取值。 */
    static Stream<Arguments> replayedOntoAnotherRequest() {
        return Stream.of(
            Arguments.of("tenantId", "2"),
            Arguments.of("userId", "101"),
            Arguments.of("subjectType", "SERVICE"),
            Arguments.of("httpMethod", "DELETE"),
            Arguments.of("rawPath", "/api/access/user/delete"),
            Arguments.of("rawPath", "/api/access/role/list"),
            Arguments.of("rawPath", "/api/example/user/list"),
            Arguments.of("clientIp", "10.0.0.1"));
    }

    private static KeyPair keyPair(String algorithm) {
        try {
            return KeyPairGenerator.getInstance(algorithm).generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 逐字段覆盖：传 null 表示沿用原值；传空串即把该头置空。 */
    private static Presentation edited(Presentation base, String tenantId, String userId, String subjectType,
                                       String keyId, String expiresAt, String signature, String httpMethod,
                                       String rawPath, String clientIp) {
        return new Presentation(
            tenantId != null ? tenantId : base.tenantId(),
            userId != null ? userId : base.userId(),
            subjectType != null ? subjectType : base.subjectType(),
            keyId != null ? keyId : base.keyId(),
            expiresAt != null ? expiresAt : base.expiresAt(),
            signature != null ? signature : base.signature(),
            httpMethod != null ? httpMethod : base.httpMethod(),
            rawPath != null ? rawPath : base.rawPath(),
            clientIp != null ? clientIp : base.clientIp());
    }

    private GatewayIdentitySigner signer(String keyId, PrivateKey privateKey, Duration timeToLive) {
        return new GatewayIdentitySigner(keyId, privateKey, timeToLive, CLOCK);
    }

    private GatewayIdentityVerifier verifier(Map<String, PublicKey> publicKeys) {
        return new GatewayIdentityVerifier(publicKeys, SERVICE, MAX_TIME_TO_LIVE, CLOCK);
    }

    private Map<String, PublicKey> currentKey() {
        return Map.of("k1", current.getPublic());
    }

    /** 凭据头取自签发结果；路径与方法按「随请求到达的事实」传入，用于构造重放变体。 */
    private Presentation presentationOf(Issued issued, String httpMethod, String rawPath, String clientIp) {
        return new Presentation(TENANT, USER, SUBJECT, issued.keyId(), Long.toString(issued.expiresAt()),
            issued.signature(), httpMethod, rawPath, clientIp);
    }

    private Issued issueFor(PrivateKey privateKey, String targetService, String clientIp) {
        return signer("k1", privateKey, TIME_TO_LIVE)
            .issue(TENANT, USER, SUBJECT, targetService, METHOD, RAW_PATH, clientIp);
    }

    @Test
    @DisplayName("为本请求签发的凭据：接受")
    void shouldAccept_whenIssuedForThisRequest() {
        assertThat(verifier(currentKey()).verify(presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP),
            METHOD, RAW_PATH, CLIENT_IP))).isEqualTo(Outcome.ACCEPTED);
    }

    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("equivalentSpellings")
    @DisplayName("原始路径是同一资源的不同写法：接受（两侧各自规范化后相等）")
    void shouldAccept_whenRawPathIsAnEquivalentSpelling(String rawPath) {
        assertThat(verifier(currentKey()).verify(presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP),
            METHOD, rawPath, CLIENT_IP))).isEqualTo(Outcome.ACCEPTED);
    }

    @Test
    @DisplayName("客户端 IP 缺失：签发侧空串占位；验签侧头缺失与空串等价，多出或去掉 IP 均拒绝")
    void shouldAcceptOnlyMatchingPresence_whenClientIpIsOptional() {
        GatewayIdentityVerifier verifier = verifier(currentKey());
        Issued withoutIp = issueFor(current.getPrivate(), SERVICE, null);
        Issued withIp = issueFor(current.getPrivate(), SERVICE, CLIENT_IP);

        assertThat(verifier.verify(presentationOf(withoutIp, METHOD, RAW_PATH, null))).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifier.verify(presentationOf(withoutIp, METHOD, RAW_PATH, ""))).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifier.verify(presentationOf(withoutIp, METHOD, RAW_PATH, CLIENT_IP)))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
        assertThat(verifier.verify(presentationOf(withIp, METHOD, RAW_PATH, ""))).isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @ParameterizedTest(name = "[{index}] 改动 {0}")
    @MethodSource("replayedOntoAnotherRequest")
    @DisplayName("凭据被挪用到另一个请求：拒绝")
    void shouldReject_whenCredentialIsReplayedOntoAnotherRequest(String field, String value) {
        Presentation valid = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP), METHOD, RAW_PATH, CLIENT_IP);
        Presentation replayed = switch (field) {
            case "tenantId" -> edited(valid, value, null, null, null, null, null, null, null, null);
            case "userId" -> edited(valid, null, value, null, null, null, null, null, null, null);
            case "subjectType" -> edited(valid, null, null, value, null, null, null, null, null, null);
            case "httpMethod" -> edited(valid, null, null, null, null, null, null, value, null, null);
            case "rawPath" -> edited(valid, null, null, null, null, null, null, null, value, null);
            case "clientIp" -> edited(valid, null, null, null, null, null, null, null, null, value);
            default -> throw new AssertionError(field);
        };

        assertThat(verifier(currentKey()).verify(replayed)).isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("凭据是给别的服务的：本服务拒绝")
    void shouldReject_whenIssuedForAnotherTargetService() {
        Issued issued = issueFor(current.getPrivate(), "example-service", CLIENT_IP);
        GatewayIdentityVerifier thisService = verifier(currentKey());

        assertThat(thisService.verify(presentationOf(issued, METHOD, RAW_PATH, CLIENT_IP)))
            .isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("到期时刻即过期：到期前 1 秒接受，到期时刻与之后拒绝")
    void shouldReject_whenExpired() {
        Issued issued = issueFor(current.getPrivate(), SERVICE, CLIENT_IP);
        assertThat(issued.expiresAt()).isEqualTo(NOW.getEpochSecond() + 60);
        Presentation presentation = presentationOf(issued, METHOD, RAW_PATH, CLIENT_IP);

        assertThat(new GatewayIdentityVerifier(currentKey(), SERVICE, MAX_TIME_TO_LIVE,
            Clock.fixed(NOW.plusSeconds(59), ZoneOffset.UTC)).verify(presentation)).isEqualTo(Outcome.ACCEPTED);
        assertThat(new GatewayIdentityVerifier(currentKey(), SERVICE, MAX_TIME_TO_LIVE,
            Clock.fixed(NOW.plusSeconds(60), ZoneOffset.UTC)).verify(presentation)).isEqualTo(Outcome.EXPIRED);
    }

    @Test
    @DisplayName("有效期上限：恰好等于上限接受，超出上限 1 秒拒绝")
    void shouldReject_whenLifetimeExceedsConfiguredMaximum() {
        Issued atLimit = signer("k1", current.getPrivate(), Duration.ofSeconds(MAX_TIME_TO_LIVE))
            .issue(TENANT, USER, SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP);
        Issued overLimit = signer("k1", current.getPrivate(), Duration.ofSeconds(MAX_TIME_TO_LIVE + 1))
            .issue(TENANT, USER, SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP);
        GatewayIdentityVerifier verifier = verifier(currentKey());

        assertThat(verifier.verify(presentationOf(atLimit, METHOD, RAW_PATH, CLIENT_IP))).isEqualTo(Outcome.ACCEPTED);
        assertThat(verifier.verify(presentationOf(overLimit, METHOD, RAW_PATH, CLIENT_IP)))
            .isEqualTo(Outcome.LIFETIME_EXCEEDED);
    }

    @Test
    @DisplayName("密钥标识未登记：拒绝；公钥清单为空时一切凭据都按未知密钥拒绝")
    void shouldReject_whenKeyIdIsUnknown() {
        Presentation presentation = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP),
            METHOD, RAW_PATH, CLIENT_IP);

        assertThat(verifier(Map.of("retired", next.getPublic())).verify(presentation)).isEqualTo(Outcome.UNKNOWN_KEY);
        assertThat(verifier(Map.of()).verify(presentation)).isEqualTo(Outcome.UNKNOWN_KEY);
    }

    @Test
    @DisplayName("密钥标识已登记，但签发方不持有对应私钥：拒绝")
    void shouldReject_whenSignedByUnregisteredKey() {
        Presentation presentation = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP),
            METHOD, RAW_PATH, CLIENT_IP);

        assertThat(verifier(Map.of("k1", next.getPublic())).verify(presentation)).isEqualTo(Outcome.INVALID_SIGNATURE);
    }

    @Test
    @DisplayName("密钥轮换：新旧标识并存时两种凭据都接受；撤销旧标识后旧凭据立即失效")
    void shouldAcceptBothThenRejectRetired_whenKeysRotate() {
        Map<String, PublicKey> publicKeys = new HashMap<>();
        publicKeys.put("k1", current.getPublic());
        publicKeys.put("k2", next.getPublic());
        Presentation oldCredential = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP),
            METHOD, RAW_PATH, CLIENT_IP);
        Presentation newCredential = presentationOf(
            signer("k2", next.getPrivate(), TIME_TO_LIVE).issue(TENANT, USER, SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP),
            METHOD, RAW_PATH, CLIENT_IP);

        GatewayIdentityVerifier rotating = verifier(publicKeys);
        assertThat(rotating.verify(oldCredential)).isEqualTo(Outcome.ACCEPTED);
        assertThat(rotating.verify(newCredential)).isEqualTo(Outcome.ACCEPTED);

        publicKeys.remove("k1");
        GatewayIdentityVerifier afterRetirement = verifier(publicKeys);
        assertThat(afterRetirement.verify(newCredential)).isEqualTo(Outcome.ACCEPTED);
        assertThat(afterRetirement.verify(oldCredential)).isEqualTo(Outcome.UNKNOWN_KEY);
    }

    @Test
    @DisplayName("身份头或签名头缺失：拒绝")
    void shouldReject_whenCredentialHeadersAreMissing() {
        Presentation valid = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP), METHOD, RAW_PATH, CLIENT_IP);
        GatewayIdentityVerifier verifier = verifier(currentKey());
        List<Presentation> missing = List.of(
            edited(valid, "", null, null, null, null, null, null, null, null),
            edited(valid, null, "", null, null, null, null, null, null, null),
            edited(valid, null, null, "", null, null, null, null, null, null),
            edited(valid, null, null, null, "", null, null, null, null, null),
            edited(valid, null, null, null, null, "", null, null, null, null),
            edited(valid, null, null, null, null, null, "", null, null, null),
            new Presentation(TENANT, USER, SUBJECT, null, valid.expiresAt(), valid.signature(), METHOD, RAW_PATH, CLIENT_IP));

        assertThat(missing).allSatisfy(presentation ->
            assertThat(verifier.verify(presentation)).isEqualTo(Outcome.MISSING_CREDENTIAL));
    }

    @Test
    @DisplayName("文法非法（过期时刻、签名编码、请求路径）：拒绝")
    void shouldReject_whenCredentialIsMalformed() {
        Presentation valid = presentationOf(issueFor(current.getPrivate(), SERVICE, CLIENT_IP), METHOD, RAW_PATH, CLIENT_IP);
        GatewayIdentityVerifier verifier = verifier(currentKey());
        List<Presentation> malformed = List.of(
            edited(valid, null, null, null, null, "abc", null, null, null, null),
            edited(valid, null, null, null, null, "-5", null, null, null, null),
            edited(valid, null, null, null, null, "1.5", null, null, null, null),
            edited(valid, null, null, null, null, "99999999999999999999", null, null, null, null),
            edited(valid, null, null, null, null, null, "not base64!!", null, null, null),
            edited(valid, null, null, null, null, null, valid.signature().substring(1), null, null, null),
            edited(valid, null, null, null, null, null, valid.signature() + "AAAA", null, null, null),
            edited(valid, null, null, null, null, null, null, "", null, null),
            edited(valid, null, null, null, null, null, null, null, "/api/access/auth/../user/list", null),
            edited(valid, null, null, null, null, null, null, null, "/api/access/auth/%2E%2E/user/list", null),
            edited(valid, null, null, null, null, null, null, null, "/api/access/user%", null),
            edited(valid, null, null, null, null, null, null, null, "api/access/user/list", null));

        assertThat(malformed).allSatisfy(presentation ->
            assertThat(verifier.verify(presentation)).isEqualTo(Outcome.MALFORMED_CREDENTIAL));
    }

    /** 对照用：按字段次序用 {@code |} 直接拼接（旧签名域的做法）。 */
    private static String joinedWithSeparator(Claims claims) {
        return String.join("|", claims.tenantId(), claims.userId(), claims.subjectType(), claims.targetService(),
            claims.httpMethod(), claims.normalizedPath(), claims.clientIp(), Long.toString(claims.expiresAt()));
    }

    @Test
    @DisplayName("签名域的字段边界不依赖分隔符：用分隔符拼接会碰撞的取值对，成帧编码后互不相同")
    void shouldNotBeAmbiguous_whenFieldContainsSeparatorLikeCharacters() {
        List<Map.Entry<Claims, Claims>> collisions = List.of(
            Map.entry(new Claims(TENANT, USER, SUBJECT, SERVICE, METHOD, "/x", "1.1.1.1|a", 1),
                new Claims(TENANT, USER, SUBJECT, SERVICE, METHOD, "/x|1.1.1.1", "a", 1)),
            Map.entry(new Claims(TENANT, USER + "|X", SUBJECT, SERVICE, METHOD, "/x", "", 1),
                new Claims(TENANT, USER, "X|" + SUBJECT, SERVICE, METHOD, "/x", "", 1)),
            Map.entry(new Claims(TENANT, USER, SUBJECT, SERVICE, METHOD + "|x", "/x", "", 1),
                new Claims(TENANT, USER, SUBJECT, SERVICE, METHOD, "x|/x", "", 1)));

        for (Map.Entry<Claims, Claims> collision : collisions) {
            assertThat(joinedWithSeparator(collision.getKey()))
                .as("对照：分隔符拼接下两行取值拼出同一字符串")
                .isEqualTo(joinedWithSeparator(collision.getValue()));
            assertThat(GatewayIdentityCredential.signingPayload(collision.getKey()))
                .isNotEqualTo(GatewayIdentityCredential.signingPayload(collision.getValue()));
        }
    }

    @Test
    @DisplayName("签发结果：过期时刻 = 取时 + 有效期；同一载荷多次签发结果相同（Ed25519 确定性签名）")
    void shouldIssueDeterministicCredential_whenPayloadAndClockAreUnchanged() {
        GatewayIdentitySigner signer = signer("k1", current.getPrivate(), TIME_TO_LIVE);

        Issued first = signer.issue(TENANT, USER, SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP);
        Issued second = signer.issue(TENANT, USER, SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP);

        assertThat(first).isEqualTo(second);
        assertThat(first.keyId()).isEqualTo("k1");
        assertThat(first.expiresAt()).isEqualTo(NOW.getEpochSecond() + 60);
        assertThat(first.signature()).hasSize(86).matches("[A-Za-z0-9_-]+");
    }

    @Test
    @DisplayName("签发侧配置非法：构造即失败，不留到请求时才暴露")
    void shouldFailFast_whenSignerIsMisconfigured() {
        assertThatThrownBy(() -> new GatewayIdentitySigner("bad kid", current.getPrivate(), TIME_TO_LIVE, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewayIdentitySigner("k1", null, TIME_TO_LIVE, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        // JDK 里 Ed25519 与 Ed448 的算法名同为 EdDSA：只认 Ed25519 的命名参数
        assertThatThrownBy(() -> new GatewayIdentitySigner("k1", keyPair("EC").getPrivate(), TIME_TO_LIVE, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewayIdentitySigner("k1", keyPair("Ed448").getPrivate(), TIME_TO_LIVE, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(keyPair("Ed25519").getPrivate().getAlgorithm()).isEqualTo("EdDSA");
        assertThatThrownBy(() -> new GatewayIdentitySigner("k1", current.getPrivate(), Duration.ZERO, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewayIdentitySigner("k1", current.getPrivate(), TIME_TO_LIVE, null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new GatewayIdentityVerifier(currentKey(), SERVICE, 0, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GatewayIdentityVerifier(currentKey(), "   ", MAX_TIME_TO_LIVE, CLOCK))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new GatewayIdentityVerifier(Map.of(), "", MAX_TIME_TO_LIVE, CLOCK)).isNotNull();
    }

    @Test
    @DisplayName("签发侧：路径未经规范化即拒绝签发（防签名域与匹配路径分裂）")
    void shouldRefuseToIssue_whenPathIsNotNormalized() {
        GatewayIdentitySigner signer = signer("k1", current.getPrivate(), TIME_TO_LIVE);

        assertThatThrownBy(() -> signer.issue(TENANT, USER, SUBJECT, SERVICE, METHOD, "/api/access//user/list", CLIENT_IP))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> signer.issue(TENANT, USER, SUBJECT, SERVICE, METHOD, "/api/access/auth/../user/list", CLIENT_IP))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> signer.issue(TENANT, "", SUBJECT, SERVICE, METHOD, RAW_PATH, CLIENT_IP))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
