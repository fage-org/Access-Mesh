package cn.ac.fage.accessmesh.e2e;

import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * E2E 的网关内部身份凭证密钥对（T-ACCESS-180）：运行期生成，仓库不落任何固定私钥。
 * <p>
 * 私钥交给 Gateway 子进程、公钥清单交给下游子进程，即生产部署里「Gateway 独占私钥签发、
 * 下游只持公钥验签」的形态。测试侧持有同一把私钥，可模拟 Gateway 直连下游为某个请求签发凭据
 * （{@link #signedHeaders}）。
 * </p>
 */
public final class E2eGatewayIdentityKeys {

    /** 与 Gateway 路由元数据 serviceCode、下游本服务标识配置同值。 */
    public static final String ACCESS_SERVICE = "access-service";
    public static final String EXAMPLE_SERVICE = "example-service";

    private static final String SUBJECT_TYPE = "LOCAL_USER";
    private static final Duration TIME_TO_LIVE = Duration.ofSeconds(60);

    public final String keyId;
    private final KeyPair keyPair;

    private E2eGatewayIdentityKeys(String keyId) {
        this.keyId = keyId;
        try {
            this.keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static E2eGatewayIdentityKeys generate() {
        return new E2eGatewayIdentityKeys("e2e-gateway-kid");
    }

    /** Gateway 子进程的签发私钥配置（环境变量 ACCESSMESH_SIGNATURE_PRIVATE_KEY 的取值形态）。 */
    public String privateKey() {
        return Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
    }

    /** 下游子进程的验签公钥清单配置（环境变量 ACCESSMESH_SIGNATURE_PUBLIC_KEYS 的取值形态）。 */
    public String publicKeys() {
        return keyId + "=" + Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    /**
     * 模拟 Gateway 直连下游时随请求注入的头：三枚身份头与三枚签名头。凭据绑定目标服务、
     * HTTP 方法与规范化路径，客户端 IP 空串占位，当前时刻起 60 秒有效。
     */
    public Map<String, String> signedHeaders(String targetService, String userId, String tenantId,
                                             String httpMethod, String path) {
        GatewayIdentitySigner.Issued issued = new GatewayIdentitySigner(keyId, keyPair.getPrivate(),
            TIME_TO_LIVE, Clock.systemUTC())
            .issue(tenantId, userId, SUBJECT_TYPE, targetService, httpMethod, RequestPathUtil.normalizedPath(path), "");
        return headersOf(userId, tenantId, keyId, issued.expiresAt(), issued.signature());
    }

    /**
     * 同 {@link #signedHeaders}，但沿用未登记的密钥标识：验签侧找不到对应公钥，须拒绝
     * （未知 kid 的真实链路用例）。
     */
    public Map<String, String> signedHeadersWithUnknownKeyId(String targetService, String userId, String tenantId,
                                                            String httpMethod, String path) {
        Map<String, String> headers = new LinkedHashMap<>(
            signedHeaders(targetService, userId, tenantId, httpMethod, path));
        headers.put(GatewayIdentityCredential.HEADER_KEY_ID, "retired-kid");
        return headers;
    }

    private static Map<String, String> headersOf(String userId, String tenantId, String keyId, long expiresAt,
                                                 String signature) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(GatewayIdentityCredential.HEADER_USER_ID, userId);
        headers.put(GatewayIdentityCredential.HEADER_TENANT_ID, tenantId);
        headers.put(GatewayIdentityCredential.HEADER_SUBJECT_TYPE, SUBJECT_TYPE);
        headers.put(GatewayIdentityCredential.HEADER_KEY_ID, keyId);
        headers.put(GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(expiresAt));
        headers.put(GatewayIdentityCredential.HEADER_SIGNATURE, signature);
        return headers;
    }
}
