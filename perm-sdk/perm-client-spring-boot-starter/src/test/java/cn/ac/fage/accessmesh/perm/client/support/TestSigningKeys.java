package cn.ac.fage.accessmesh.perm.client.support;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Base64;

/**
 * 测试用 Ed25519 密钥对与验签配置（T-ACCESS-180）：运行期生成，仓库不落任何固定私钥。
 * 模拟 Gateway 侧的签发密钥——公钥进被测服务的验签清单，私钥供测试签发凭据。
 */
public final class TestSigningKeys {

    /** 被测服务编码；Gateway 路由元数据 serviceCode 与下游 perm.client.signature.target-service 取同值。 */
    public static final String TARGET_SERVICE = "example-service";

    public final String keyId;
    public final KeyPair keyPair;

    private TestSigningKeys(String keyId) {
        this.keyId = keyId;
        try {
            this.keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static TestSigningKeys generate() {
        return new TestSigningKeys("starter-test-kid");
    }

    public PrivateKey privateKey() {
        return keyPair.getPrivate();
    }

    public PublicKey publicKey() {
        return keyPair.getPublic();
    }

    /** 公钥清单配置文本（{@code perm.client.signature.public-keys} / ACCESSMESH_SIGNATURE_PUBLIC_KEYS 的取值形态）。 */
    public String publicKeys() {
        return keyId + "=" + Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }
}
