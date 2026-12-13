package cn.ac.fage.accessmesh.access.it;

import cn.ac.fage.accessmesh.access.infrastructure.SignatureVerifier;
import cn.ac.fage.accessmesh.perm.common.security.Ed25519Keys;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner.Issued;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * 测试侧模拟 Gateway 签发内部身份凭证（T-ACCESS-180）；不封装内部密钥头、Bearer 令牌或请求动作。
 * <p>
 * 签名域绑定本服务、HTTP 方法、规范化路径与客户端 IP，所以凭据必须按「请求自身的方法与路径」签发：
 * {@link #signedByGateway} 作为 MockMvc 后处理器在请求成型后签发，{@link #sign} 就地写入请求。
 * 客户端 IP 取请求携带的转发 IP 头首段，没有该头即空串占位——与被测服务的取法一致。
 * 负向用例用 {@link #issue} / {@link #issueWith} 按指定条件签发后再经 {@link #carrying} 写入。
 * </p>
 * <p>
 * 密钥对是固定值，仅用于测试上下文；公钥经 {@code application-test.yml} 或逐类显式属性配给被测服务。
 * </p>
 */
public final class GatewayTestSignatures {

    /** 测试用密钥标识。 */
    public static final String KID = "access-service-test-kid";

    /** 公钥清单配置值（{@code kid=<公钥>}）；逐类显式提供属性的上下文用它，与 application-test.yml 默认值同源。 */
    public static final String PUBLIC_KEYS =
        "access-service-test-kid=MCowBQYDK2VwAyEAzDD0SGgXyaE3LOlqi4fGOtEUjToouWJtQwK9EBxZSG8=";

    /** 被测服务编码（{@code perm.signature.target-service}）。 */
    public static final String TARGET_SERVICE = "access-service";

    /** 登录时写入会话的主体类型码（本地用户）。 */
    public static final String SUBJECT_TYPE = "LOCAL_USER";

    private static final Duration TIME_TO_LIVE = Duration.ofSeconds(60);
    private static final PrivateKey PRIVATE_KEY = Ed25519Keys.parsePrivateKey(
        "MC4CAQAwBQYDK2VwBCIEIFLMdWaHxNpuqfcuXKf2+jQ6qD6c3JnpXofD+O3xaQvd");
    private static final GatewayIdentitySigner SIGNER =
        new GatewayIdentitySigner(KID, PRIVATE_KEY, TIME_TO_LIVE, Clock.systemUTC());
    private static final PrivateKey UNREGISTERED_PRIVATE_KEY = generatePrivateKey();

    private GatewayTestSignatures() {
    }

    /** MockMvc 后处理器：按请求自身的方法与 URI 签发并写入身份头与签名头。 */
    public static RequestPostProcessor signedByGateway(String userId, String tenantId) {
        return request -> sign(request, userId, tenantId);
    }

    /**
     * 就地签发：写入 X-User-Id / X-Tenant-Id / X-User-Type 与三枚签名头（同名头先移除再写）。
     * 没有用户标识的请求（匿名、服务身份）不带用户身份头，原样返回。
     */
    public static MockHttpServletRequest sign(MockHttpServletRequest request, String userId, String tenantId) {
        if (userId == null || userId.isBlank()) {
            return request;
        }
        return carry(request, userId, tenantId,
            issueAt(SIGNER, userId, tenantId, request.getMethod(), request.getRequestURI(),
                forwardedClientIp(request)));
    }

    /** 按默认条件签发：登记密钥、当前时刻起 60 秒有效、客户端 IP 空串占位。 */
    public static Issued issue(String userId, String tenantId, String httpMethod, String path) {
        return issue(userId, tenantId, httpMethod, path, "");
    }

    /** 按默认条件签发，客户端 IP 取给定值（被测请求携带的转发 IP 头）。 */
    public static Issued issue(String userId, String tenantId, String httpMethod, String path, String clientIp) {
        return issueAt(SIGNER, userId, tenantId, httpMethod, path, clientIp);
    }

    /**
     * 登记密钥、指定签发时刻与有效期（过期、有效期超上限的负向用例），客户端 IP 空串占位。
     *
     * @param signedAt 签发时刻；过期时刻 = 签发时刻 + 有效期
     */
    public static Issued issue(String userId, String tenantId, String httpMethod, String path,
                               Duration timeToLive, Instant signedAt) {
        return issueAt(new GatewayIdentitySigner(KID, PRIVATE_KEY, timeToLive, Clock.fixed(signedAt, ZoneOffset.UTC)),
            userId, tenantId, httpMethod, path, "");
    }

    /** 沿用登记的密钥标识、换一把私钥签发（他人私钥签发的负向用例）；其余条件同默认。 */
    public static Issued issueWith(PrivateKey privateKey, String userId, String tenantId,
                                   String httpMethod, String path) {
        return issueAt(new GatewayIdentitySigner(KID, privateKey, TIME_TO_LIVE, Clock.systemUTC()),
            userId, tenantId, httpMethod, path, "");
    }

    /** 一把不在被测服务公钥清单里的 Ed25519 私钥（{@link #issueWith} 用）。 */
    public static PrivateKey unregisteredPrivateKey() {
        return UNREGISTERED_PRIVATE_KEY;
    }

    /**
     * 不经 Spring 容器的验签器（单测用）：与生产装配同形——公钥清单取测试密钥对，
     * 本服务标识取 {@link #TARGET_SERVICE}；有效期上限由被测类取协议常量，无需注入。
     */
    public static SignatureVerifier verifier() {
        return verifier(TARGET_SERVICE);
    }

    /** 同 {@link #verifier()}，本服务标识取给定值。 */
    public static SignatureVerifier verifier(String targetService) {
        SignatureVerifier verifier = new SignatureVerifier();
        ReflectionTestUtils.setField(verifier, "publicKeys", PUBLIC_KEYS);
        ReflectionTestUtils.setField(verifier, "targetService", targetService);
        verifier.validateConfiguration();
        return verifier;
    }

    /** MockMvc 后处理器：把给定凭据连同身份头写入请求。 */
    public static RequestPostProcessor carrying(String userId, String tenantId, Issued issued) {
        return request -> carry(request, userId, tenantId, issued);
    }

    /** 把凭据连同身份头写入请求（同名头先移除再写）。 */
    public static MockHttpServletRequest carry(MockHttpServletRequest request, String userId, String tenantId,
                                              Issued issued) {
        put(request, GatewayIdentityCredential.HEADER_USER_ID, userId);
        put(request, GatewayIdentityCredential.HEADER_TENANT_ID, tenantId);
        put(request, GatewayIdentityCredential.HEADER_SUBJECT_TYPE, SUBJECT_TYPE);
        put(request, GatewayIdentityCredential.HEADER_KEY_ID, issued.keyId());
        put(request, GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(issued.expiresAt()));
        put(request, GatewayIdentityCredential.HEADER_SIGNATURE, issued.signature());
        return request;
    }

    private static Issued issueAt(GatewayIdentitySigner signer, String userId, String tenantId,
                                  String httpMethod, String path, String clientIp) {
        return signer.issue(tenantId, userId, SUBJECT_TYPE, TARGET_SERVICE, httpMethod,
            RequestPathUtil.normalizedPath(path), clientIp);
    }

    private static PrivateKey generatePrivateKey() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 与被测服务同形：经协议类从转发 IP 头取客户端 IP，没有该头即空串占位。 */
    private static String forwardedClientIp(MockHttpServletRequest request) {
        return GatewayIdentityCredential.clientIp(
            request.getHeader(GatewayIdentityCredential.FORWARDED_FOR_HEADER));
    }

    private static void put(MockHttpServletRequest request, String name, String value) {
        request.removeHeader(name);
        request.addHeader(name, value);
    }
}
