package cn.ac.fage.accessmesh.e2e;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

/**
 * E2E 的 OAuth2 协议面签名密钥（T-ACCESS-183）：运行期生成，仓库不落任何固定私钥。
 * <p>
 * access-service 子进程用它签发访问令牌与 ID 令牌，即环境变量 {@code ACCESS_OAUTH2_SIGNING_ACTIVE_KID} 与
 * {@code ACCESS_OAUTH2_SIGNING_KEYS} 的取值形态。这两项与对外地址没有默认值，缺失时 access-service 启动失败，
 * 所以每个拉起 access-service 子进程的用例都要带上。
 * </p>
 */
public final class E2eOAuth2SigningKeys {

    /**
     * 各租户 Issuer 的对外地址前缀（Issuer = 本地址 + /oauth2/{tenantCode}）。协议请求经 Gateway 进入，
     * 这里只需是合法的对外地址形态。
     */
    public static final String PUBLIC_BASE_URL = "http://127.0.0.1";

    public final String keyId;

    private final KeyPair keyPair;

    private E2eOAuth2SigningKeys() {
        this.keyId = "e2e-oauth2-kid";
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            this.keyPair = generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static E2eOAuth2SigningKeys generate() {
        return new E2eOAuth2SigningKeys();
    }

    /** access-service 子进程的签名密钥清单（环境变量 ACCESS_OAUTH2_SIGNING_KEYS 的取值形态）。 */
    public String signingKeys() {
        return keyId + "=" + Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
    }
}
