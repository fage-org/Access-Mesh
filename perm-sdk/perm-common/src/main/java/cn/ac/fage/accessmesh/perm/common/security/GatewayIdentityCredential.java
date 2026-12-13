package cn.ac.fage.accessmesh.perm.common.security;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 网关内部身份凭证的线格式协议（T-ACCESS-180）：请求头名、签名载荷、签名域编码与可接受的有效期上限。
 * <p>
 * Gateway 独占私钥签发（{@link GatewayIdentitySigner}），下游服务只持公钥验签
 * （{@link GatewayIdentityVerifier}）。签发侧与验签侧都只经由本类取请求头名和构造签名域，
 * 不得各自另写一份：两侧请求头名或字段次序漂移时，现象是全部用户请求被下游拒绝。
 * </p>
 * <p>
 * 签名域覆盖八元组 {@code tenantId | userId | subjectType | targetService | httpMethod | normalizedPath | clientIp | exp}：
 * 凭证只能用于同一租户、同一用户、同一目标服务的同一方法同一路径，重放到其他服务、路径或方法即验签失败。
 * </p>
 */
public final class GatewayIdentityCredential {

    /** 租户 ID 头（Gateway 注入）。 */
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";
    /** 用户 ID 头（Gateway 注入）。 */
    public static final String HEADER_USER_ID = "X-User-Id";
    /** 主体类型码头（Gateway 注入，取会话里的 subjectTypeCode）。 */
    public static final String HEADER_SUBJECT_TYPE = "X-User-Type";
    /** Ed25519 签名头，Base64URL 无填充。 */
    public static final String HEADER_SIGNATURE = "X-User-Signature";
    /** 凭证过期时刻头（秒级 Unix 时间）。 */
    public static final String HEADER_EXPIRES_AT = "X-Signature-Expires-At";
    /** 签名密钥标识头；验签侧据此选公钥，未登记的标识直接拒绝。 */
    public static final String HEADER_KEY_ID = "X-Signature-Key-Id";
    /** 转发 IP 头：Gateway 重建为单值（值=Gateway 观测的直连对端），下游取它得到参与签名的客户端 IP。 */
    public static final String FORWARDED_FOR_HEADER = "X-Forwarded-For";

    /**
     * 下游可接受的最长凭证有效期（秒）。这是协议常量，不提供配置：Gateway 的有效期（默认 60 秒）须短于此值，
     * 到期时刻晚于「现在 + 本值」的凭证按有效期超上限拒绝，长寿命凭证不会被当作短时凭证接受。
     */
    public static final long MAX_TIME_TO_LIVE_SECONDS = 300;

    /** 密钥标识的合法字符集：须能安全放进 HTTP 头，且不是公钥清单 {@code kid=key} 语法里的分隔符。 */
    private static final String KEY_ID_PATTERN = "[A-Za-z0-9._-]{1,64}";

    /** 签名域前缀：与使用同一密钥的其他签名用途隔离，凭证签名不能挪作他用。 */
    private static final String SIGNING_DOMAIN = "accessmesh-gateway-identity-v1";

    private GatewayIdentityCredential() {
    }

    /**
     * 凭证载荷；字段次序即签名域次序。
     *
     * @param tenantId       租户 ID
     * @param userId         用户 ID
     * @param subjectType    主体类型码
     * @param targetService  目标服务编码（路由元数据 serviceCode）
     * @param httpMethod     HTTP 方法名
     * @param normalizedPath 规范化路径（{@code RequestPathUtil#normalizedPath} 的结果）
     * @param clientIp       网关观测的客户端 IP；缺失时为空串占位
     * @param expiresAt      过期时刻（秒级 Unix 时间）
     */
    public record Claims(String tenantId, String userId, String subjectType, String targetService,
                         String httpMethod, String normalizedPath, String clientIp, long expiresAt) {

        public Claims {
            tenantId = requireText(tenantId, "tenantId");
            userId = requireText(userId, "userId");
            subjectType = requireText(subjectType, "subjectType");
            targetService = requireText(targetService, "targetService");
            httpMethod = requireText(httpMethod, "httpMethod");
            normalizedPath = requireText(normalizedPath, "normalizedPath");
            clientIp = clientIp == null ? "" : clientIp;
        }
    }

    /**
     * 密钥标识是否合法。
     */
    public static boolean isValidKeyId(String keyId) {
        return keyId != null && keyId.matches(KEY_ID_PATTERN);
    }

    /**
     * 从转发 IP 头取参与签名的客户端 IP：首段去首尾空白；头缺失或空白返回空串，
     * 与 Gateway 签发侧「对端地址不可得时以空串参与签名」同形。
     * <p>
     * 下游服务必须经由本方法取值：任一侧改从别处取（例如回落到本服务观测的 remoteAddr），
     * 同一份凭据就会验签失败。
     * </p>
     */
    public static String clientIp(String forwardedForHeader) {
        if (forwardedForHeader == null || forwardedForHeader.isBlank()) {
            return "";
        }
        return forwardedForHeader.split(",")[0].trim();
    }

    /**
     * 构造签名域字节：签名域前缀与八个字段逐个按「UTF-8 字节长度:字节」成帧后顺序拼接。
     * <p>
     * 长度前缀使字段边界不依赖任何分隔字符——路径、IP 等字段取值由请求方影响，用 {@code |} 之类
     * 的分隔符拼接会让「一个字段里出现分隔符」被验签侧读成另一组字段取值。改动本方法等于改动协议，
     * Gateway 与全部下游服务必须同步升级。
     * </p>
     */
    public static byte[] signingPayload(Claims claims) {
        Objects.requireNonNull(claims, "claims");
        ByteArrayOutputStream payload = new ByteArrayOutputStream(256);
        frame(payload, SIGNING_DOMAIN);
        frame(payload, claims.tenantId());
        frame(payload, claims.userId());
        frame(payload, claims.subjectType());
        frame(payload, claims.targetService());
        frame(payload, claims.httpMethod());
        frame(payload, claims.normalizedPath());
        frame(payload, claims.clientIp());
        frame(payload, Long.toString(claims.expiresAt()));
        return payload.toByteArray();
    }

    private static void frame(ByteArrayOutputStream payload, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        payload.writeBytes(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
        payload.write(':');
        payload.writeBytes(bytes);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
