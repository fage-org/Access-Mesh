package cn.ac.fage.accessmesh.perm.common.security;

import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;

import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;

/**
 * 网关内部身份凭证签发器（T-ACCESS-180，仅 Gateway 持有）。
 * <p>
 * 用 Ed25519 私钥对八元组载荷签名，输出短时 {@code exp}。实例不可变、线程安全；
 * {@link Signature} 不是线程安全对象，每次签发新建，不在线程间共享。构造即校验密钥与标识，
 * 配置缺失或非法时抛出，由 Gateway 启动失败暴露。
 * </p>
 */
public final class GatewayIdentitySigner {

    private static final String ALGORITHM = "Ed25519";
    private static final Base64.Encoder SIGNATURE_ENCODING = Base64.getUrlEncoder().withoutPadding();

    private final String keyId;
    private final PrivateKey privateKey;
    private final Duration timeToLive;
    private final Clock clock;

    /**
     * @param keyId       密钥标识；随凭证下发，验签侧据此选公钥
     * @param privateKey  Ed25519 私钥
     * @param timeToLive  凭证有效期，必须为正
     * @param clock       取时来源
     * @throws IllegalArgumentException 任一参数为空、密钥标识非法或有效期非正
     */
    public GatewayIdentitySigner(String keyId, PrivateKey privateKey, Duration timeToLive, Clock clock) {
        if (!GatewayIdentityCredential.isValidKeyId(keyId)) {
            throw new IllegalArgumentException("gateway signature key id must match [A-Za-z0-9._-]{1,64}");
        }
        if (!Ed25519Keys.isEd25519(privateKey)) {
            throw new IllegalArgumentException("gateway signature private key must be an Ed25519 key");
        }
        if (timeToLive == null || timeToLive.isZero() || timeToLive.isNegative()) {
            throw new IllegalArgumentException("gateway signature time-to-live must be positive");
        }
        this.keyId = keyId;
        this.privateKey = privateKey;
        this.timeToLive = timeToLive;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * 签发一份凭证。
     *
     * @param normalizedPath 已规范化路径；未规范化会被断言拒绝，防止签名域与匹配路径分裂
     * @param clientIp       网关观测的客户端 IP；缺失传 {@code null} 或空串
     */
    public Issued issue(String tenantId, String userId, String subjectType, String targetService,
                        String httpMethod, String normalizedPath, String clientIp) {
        if (!normalizedPath.equals(RequestPathUtil.normalizedPath(normalizedPath))) {
            throw new IllegalArgumentException("path must be normalized before signing");
        }
        long expiresAt = clock.instant().getEpochSecond() + timeToLive.toSeconds();
        GatewayIdentityCredential.Claims claims = new GatewayIdentityCredential.Claims(
            tenantId, userId, subjectType, targetService, httpMethod, normalizedPath, clientIp, expiresAt);
        return new Issued(keyId, expiresAt, SIGNATURE_ENCODING.encodeToString(sign(claims)));
    }

    private byte[] sign(GatewayIdentityCredential.Claims claims) {
        try {
            Signature signer = Signature.getInstance(ALGORITHM);
            signer.initSign(privateKey);
            signer.update(GatewayIdentityCredential.signingPayload(claims));
            return signer.sign();
        } catch (GeneralSecurityException e) {
            // 私钥在构造时已校验；走到这里属于运行环境不具备 Ed25519，不降级为「不签名放行」
            throw new IllegalStateException("gateway identity signing failed", e);
        }
    }

    /**
     * 签发结果：分别写入 {@code X-Signature-Key-Id}、{@code X-Signature-Expires-At} 与 {@code X-User-Signature} 头。
     */
    public record Issued(String keyId, long expiresAt, String signature) {
    }
}
