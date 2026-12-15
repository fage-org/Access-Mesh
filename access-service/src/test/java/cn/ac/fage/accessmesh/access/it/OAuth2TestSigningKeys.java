package cn.ac.fage.accessmesh.access.it;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/**
 * 标准 OAuth2/OIDC 协议面的测试签名密钥（T-ACCESS-183）。
 * <p>
 * 固定的 RSA-2048 密钥对，仅用于测试上下文；经 {@code application-test.yml} 或逐类显式属性配给被测服务，
 * 两处取值同源（{@link #SIGNING_KEYS} 与 yml 里的字面值一致，由单测锁定）。需要多密钥轮换、或要指定
 * 当前密钥不在清单首位的用例，用 {@link #generate} 在运行期生成。
 * </p>
 */
public final class OAuth2TestSigningKeys {

    /** 测试用密钥标识。 */
    public static final String KID = "access-service-test-kid";

    /** 测试上下文里各租户 Issuer 的对外地址前缀，与 application-test.yml 默认值同源。 */
    public static final String PUBLIC_BASE_URL = "http://127.0.0.1:9100";

    /** 私钥：PKCS#8 DER 的 Base64（环境变量 ACCESS_OAUTH2_SIGNING_KEYS 里等号后面的部分，由 openssl pkcs8 -topk8 -nocrypt 生成）。 */
    public static final String PRIVATE_KEY = "MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQCaB2djkzZMeXoainRkhCTrQvVc7D+w2EUZcIGSyE7qrsF/YxhoXNcXV3gedaTJluMcLTJl0qgCdFaWhBCUhG+zkoW1m5jfYEnNBLrHQHtwndgLPqTz5rVdrMSeyWaWr38iL/8/uvzGl+w9fzQ/VybyBLQXK8kp7RdA4t1GuDBSqaBbFh0bWzawZ/Va5LLAhTWOXXndx1dNoIBygvIEq/xrT9mLob0ya3te4bU2VLgQYVbG1BtmJ3Dmr1siMaL+1sqwwtcBr0N9R6OsbD9yrc121431OUo0ITKReM0I/mDTu9Ap0jibQOUHYbN5u5z0dLyfwumdwq1OYCG1ePPHBWDJAgMBAAECggEAEXyys77kZMVL5BSBB2JrUJxu/+hAiOLc4XkA9Pmx3/oMNNq6zCpyLw+6rvabSVnMmgfVl3LVqUWtCPSgb0Qj7Ga/sHEkZ4PmjRSy4elDunLpMsmfb6NrRuHVBtQFxijRjb+WQpWHmkJoS0kUVPafkM2Q5qqNcamdwLug9KT3s4KqdTV733I0n1qKe1XxiohVuT47YUU2TU6VRJ5bI6ytM/wHMWyPMoerjUv7VRVa8zzGcRdgNT6OgBkzgnymSb1ELZLfxxdj5EcfRD/MLtezZZchdODTb8HBSJ1/Tvdy76Uom1YlcK6ZhL8adZmKTdfO3UbSTwXTk7QV0+GCYoszQQKBgQDPMYTOw1X+8w95OvvTsUdYKpktU3RFolEv45LJbEhaLSBkOIv24+Kw5GQNOQXXjnQaHmjgF8xcVqRSrXNSxYFvCfwwkuFG2nBpRtSwSB+5yYrqu7PO2/yN+PnjMsoqiF7yLFWllxYPRNYYgTfVEytIfZ5QDiqJ5/oXSwkFjfLc2QKBgQC+T+GJ5018XGZ6B7UYFrqy/5ySm9EhlNiySFCf++pss4C8r1HTnnKPyFEUExkZSrs0O6HpAIlvM2FJL1uO0BUtCVS8a21SrjG/4WaeXnX79gQf7hNubAGU4GDGsSO3td06dQ6VxlIV7tbYRpmQMoz8blRNHZEztSG+Pcz5JSXtcQKBgQCIfYGUx9+N3UbzQOUGVsG+FgnkbxaojL5ZAtz+7eNX7GRrQUkK8qKyjzJN96OelcxsLF5ASc0pgzYq9PKEs3GJ2ZUV1pyrFVl6MNwJ6OlldZya994Cxq7ARCUyA5JkpIOPm58sP7SbiGhVqkJCjqcz0PUKndpuELCSya5+xz0XOQKBgHAWTijRkWKIbVa8CV3ZrTZVtBrpKMAVkZdXXh0L2yMQiecXfyMbNDAY9B/Vq7eoux9la9P2m/thkI/xE4TGa2JuF3kt8GJ89BImKDFoQycV25IOv2UOudO8X2NG21mNBHI0lVWDS79dPy58Tl+OVlkqhf4xRt7kdK4+aeXnijIRAoGBAIJQQ+QUcIgywx7NSrXlJk2J5M78rGC7p+EqF4JwoTIVY5RYYNgQpN5sJ541Gp4/akGOuYCNVY8d9XTYTFk+nRSwlz9VgTzWw7PkiTJaQqbCH2Kq2/pweA+3nRNl8CVpZYr0NPxQSKOrj4t0nwjAfgv7/fpm6JdtwyejZd5sq8/l";

    /** 签名密钥清单配置值（{@code kid=<私钥>}）；逐类显式提供属性的上下文用它。 */
    public static final String SIGNING_KEYS = KID + "=" + PRIVATE_KEY;

    private OAuth2TestSigningKeys() {
    }

    /** 运行期生成的一对 RSA-2048 密钥。 */
    public record RsaKey(String kid, String privateKey, PrivateKey key, RSAPublicKey publicKey) {
        /** 密钥清单条目 {@code kid=<私钥>}。 */
        public String entry() {
            return kid + "=" + privateKey;
        }
    }

    public static RsaKey generate(String kid) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            String encoded = Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded());
            return new RsaKey(kid, encoded, pair.getPrivate(), (RSAPublicKey) pair.getPublic());
        }
        catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 从 PKCS#8 DER 的 Base64 还原私钥。 */
    public static PrivateKey parse(String privateKey) {
        try {
            return KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
        }
        catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
