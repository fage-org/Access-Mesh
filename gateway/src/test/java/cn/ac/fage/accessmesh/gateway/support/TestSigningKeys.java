package cn.ac.fage.accessmesh.gateway.support;

import cn.ac.fage.accessmesh.gateway.config.GatewayProperties;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * 测试用 Ed25519 密钥对与网关签名配置（T-ACCESS-180）：运行期生成，仓库不落任何固定私钥。
 */
public final class TestSigningKeys {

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
        return new TestSigningKeys("test-kid");
    }

    public static TestSigningKeys generate(String keyId) {
        return new TestSigningKeys(keyId);
    }

    /** 私钥配置文本（环境变量 ACCESSMESH_SIGNATURE_PRIVATE_KEY 的取值形态）。 */
    public String privateKey() {
        return Base64.getEncoder().encodeToString(keyPair.getPrivate().getEncoded());
    }

    /** 下游公钥清单配置文本（环境变量 ACCESSMESH_SIGNATURE_PUBLIC_KEYS 的取值形态）。 */
    public String publicKeys() {
        return keyId + "=" + Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    public PublicKey publicKey() {
        return keyPair.getPublic();
    }

    public Map<String, PublicKey> publicKeyMap() {
        return Map.of(keyId, keyPair.getPublic());
    }

    /** 带签名配置的网关属性；其余取默认值。 */
    public GatewayProperties gatewayProperties(Duration timeToLive) {
        GatewayProperties properties = new GatewayProperties();
        properties.getSignature().setActiveKid(keyId);
        properties.getSignature().setPrivateKey(privateKey());
        properties.getSignature().setTimeToLive(timeToLive);
        return properties;
    }
}
