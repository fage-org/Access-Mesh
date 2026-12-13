package cn.ac.fage.accessmesh.perm.common.security;

import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;

import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;

/**
 * 网关内部身份凭证验签器（T-ACCESS-180，下游服务持有）。
 * <p>
 * 只持公钥，不持任何私钥：下游服务泄露只能重放已捕获的凭证，重放范围被签名域限定在同一目标服务的
 * 同一方法同一路径、有效期之内；经 Gateway 的重放还须来自同一客户端 IP（Gateway 按直连对端重建转发 IP 头——
 * 直连下游时该头由连接方自报，这一项不构成约束）。实例不可变、线程安全。
 * </p>
 * <p>
 * 验证次序由廉到贵：头齐全 → 文法合法（过期时刻、签名编码、路径规范化）→ 有效期 → 密钥标识已登记 → 验签。
 * 任一步失败都返回对应的 {@link Outcome}，不存在「配置不全则跳过验签」的分支：公钥清单为空时
 * 一切凭证都是 {@link Outcome#UNKNOWN_KEY}。
 * </p>
 */
public final class GatewayIdentityVerifier {

    /** Ed25519 签名固定 64 字节。 */
    private static final int SIGNATURE_BYTES = 64;
    private static final String ALGORITHM = "Ed25519";

    private final Map<String, PublicKey> publicKeys;
    private final String targetService;
    private final long maxTimeToLiveSeconds;
    private final Clock clock;

    /**
     * @param publicKeys            已登记的公钥：密钥标识 → 公钥；可为空（对一切凭证拒绝）
     * @param targetService         本服务编码，重建签名域用；与 Gateway 路由元数据 serviceCode 一致
     * @param maxTimeToLiveSeconds  可接受的最长有效期（秒），防止把长寿命凭证当短时凭证放行
     * @param clock                 取时来源
     */
    public GatewayIdentityVerifier(Map<String, PublicKey> publicKeys, String targetService,
                                   long maxTimeToLiveSeconds, Clock clock) {
        this.publicKeys = Map.copyOf(Objects.requireNonNull(publicKeys, "publicKeys"));
        this.targetService = Objects.requireNonNull(targetService, "targetService");
        if (!this.publicKeys.isEmpty() && this.targetService.isBlank()) {
            throw new IllegalArgumentException("targetService must not be blank when publicKeys are configured");
        }
        if (maxTimeToLiveSeconds <= 0) {
            throw new IllegalArgumentException("max time-to-live must be positive");
        }
        this.maxTimeToLiveSeconds = maxTimeToLiveSeconds;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 验证一份随请求到达的凭证。
     *
     * @return {@link Outcome#ACCEPTED} 表示凭据有效；其余取值即拒绝原因
     */
    public Outcome verify(Presentation presentation) {
        if (isBlank(presentation.signature()) || isBlank(presentation.keyId()) || isBlank(presentation.expiresAt())
            || isBlank(presentation.tenantId()) || isBlank(presentation.userId())
            || isBlank(presentation.subjectType())) {
            return Outcome.MISSING_CREDENTIAL;
        }
        long expiresAt = parseEpochSecond(presentation.expiresAt());
        byte[] signature = decodeSignature(presentation.signature());
        String normalizedPath;
        try {
            normalizedPath = RequestPathUtil.normalizedPath(presentation.rawPath());
        } catch (IllegalArgumentException e) {
            return Outcome.MALFORMED_CREDENTIAL;
        }
        if (expiresAt < 0 || signature == null || isBlank(presentation.httpMethod())) {
            return Outcome.MALFORMED_CREDENTIAL;
        }
        long now = clock.instant().getEpochSecond();
        if (expiresAt <= now) {
            return Outcome.EXPIRED;
        }
        if (expiresAt > now + maxTimeToLiveSeconds) {
            return Outcome.LIFETIME_EXCEEDED;
        }
        PublicKey publicKey = publicKeys.get(presentation.keyId());
        if (publicKey == null) {
            return Outcome.UNKNOWN_KEY;
        }
        GatewayIdentityCredential.Claims claims = new GatewayIdentityCredential.Claims(
            presentation.tenantId(), presentation.userId(), presentation.subjectType(), targetService,
            presentation.httpMethod(), normalizedPath, presentation.clientIp(), expiresAt);
        return matches(claims, signature, publicKey) ? Outcome.ACCEPTED : Outcome.INVALID_SIGNATURE;
    }

    private static boolean matches(GatewayIdentityCredential.Claims claims, byte[] signature, PublicKey publicKey) {
        try {
            Signature verifier = Signature.getInstance(ALGORITHM);
            verifier.initVerify(publicKey);
            verifier.update(GatewayIdentityCredential.signingPayload(claims));
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            // 公钥在登记时已校验；验签过程中的算法异常按验签失败处理，不向上抛成 500
            return false;
        }
    }

    private static long parseEpochSecond(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Base64URL 无填充解码；长度不是 64 字节视为文法非法。 */
    private static byte[] decodeSignature(String value) {
        try {
            byte[] signature = Base64.getUrlDecoder().decode(value.trim());
            return signature.length == SIGNATURE_BYTES ? signature : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 验签结论。 */
    public enum Outcome {
        /** 凭据有效。 */
        ACCEPTED,
        /** 身份头或签名头缺失。 */
        MISSING_CREDENTIAL,
        /** 过期时刻、签名编码或请求路径文法非法。 */
        MALFORMED_CREDENTIAL,
        /** 凭证已过期。 */
        EXPIRED,
        /** 凭证声明的有效期超过本服务接受的上限。 */
        LIFETIME_EXCEEDED,
        /** 密钥标识未登记。 */
        UNKNOWN_KEY,
        /** 签名与载荷不匹配：任一字段被改动，或签发方不持有已登记的私钥。 */
        INVALID_SIGNATURE
    }

    /**
     * 待验凭据：身份头与签名头原值，加上只能取自本次请求的事实（方法、原始路径、客户端 IP）。
     *
     * @param clientIp 网关重建的客户端 IP；缺失传 {@code null} 或空串
     */
    public record Presentation(String tenantId, String userId, String subjectType, String keyId, String expiresAt,
                               String signature, String httpMethod, String rawPath, String clientIp) {
    }
}
