package cn.ac.fage.accessmesh.example.it;

import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityCredential;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentitySigner.Issued;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import org.springframework.http.HttpHeaders;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;

/**
 * 测试侧模拟 Gateway 签发内部身份凭证（T-ACCESS-180）：运行期生成密钥对，仓库不落任何固定私钥。
 * <p>
 * 凭据绑定目标服务、HTTP 方法、规范化路径与客户端 IP，所以必须按「请求自身的方法与路径」签发
 * （{@link #sign}）；负向用例用 {@link #issue} 指定签发时刻与有效期后再经 {@link #carry} 写入。
 * 公钥清单经 {@link #publicKeys()} 配给被测服务（{@code perm.client.signature.public-keys}）。
 * </p>
 */
public final class GatewayTestCredential {

    /** 被测服务编码（Gateway 路由元数据 serviceCode = perm.client.signature.target-service）。 */
    public static final String TARGET_SERVICE = "example-service";

    /** 登录时写入会话的主体类型码（本地用户）。 */
    public static final String SUBJECT_TYPE = "LOCAL_USER";

    private static final String KID = "example-test-kid";
    private static final Duration TIME_TO_LIVE = Duration.ofSeconds(60);
    private static final KeyPair KEY_PAIR = generateKeyPair();
    private static final GatewayIdentitySigner SIGNER =
        new GatewayIdentitySigner(KID, KEY_PAIR.getPrivate(), TIME_TO_LIVE, Clock.systemUTC());

    private GatewayTestCredential() {
    }

    /** 公钥清单配置文本（{@code kid=<公钥>}）。 */
    public static String publicKeys() {
        return KID + "=" + Base64.getEncoder().encodeToString(KEY_PAIR.getPublic().getEncoded());
    }

    /** 登记密钥、当前时刻起 60 秒有效、客户端 IP 空串占位。 */
    public static Issued issue(String userId, String tenantId, String httpMethod, String path) {
        return issue(userId, tenantId, httpMethod, path, TIME_TO_LIVE, Instant.now());
    }

    /** 登记密钥、指定签发时刻与有效期（过期、有效期超上限的负向用例）。 */
    public static Issued issue(String userId, String tenantId, String httpMethod, String path,
                               Duration timeToLive, Instant signedAt) {
        return new GatewayIdentitySigner(KID, KEY_PAIR.getPrivate(), timeToLive, Clock.fixed(signedAt, ZoneOffset.UTC))
            .issue(tenantId, userId, SUBJECT_TYPE, TARGET_SERVICE, httpMethod,
                RequestPathUtil.normalizedPath(path), "");
    }

    /** 写入身份头与一份按给定方法、路径签发的凭据（同名头覆盖）。 */
    public static void sign(HttpHeaders headers, String httpMethod, String path, String userId, String tenantId) {
        carry(headers, userId, tenantId, issue(userId, tenantId, httpMethod, path));
    }

    /** 写入身份头与给定凭据（同名头覆盖）。 */
    public static void carry(HttpHeaders headers, String userId, String tenantId, Issued issued) {
        headers.set(GatewayIdentityCredential.HEADER_USER_ID, userId);
        headers.set(GatewayIdentityCredential.HEADER_TENANT_ID, tenantId);
        headers.set(GatewayIdentityCredential.HEADER_SUBJECT_TYPE, SUBJECT_TYPE);
        headers.set(GatewayIdentityCredential.HEADER_KEY_ID, issued.keyId());
        headers.set(GatewayIdentityCredential.HEADER_EXPIRES_AT, Long.toString(issued.expiresAt()));
        headers.set(GatewayIdentityCredential.HEADER_SIGNATURE, issued.signature());
    }

    private static KeyPair generateKeyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
