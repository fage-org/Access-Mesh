package cn.ac.fage.accessmesh.perm.common.security;

import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.security.interfaces.EdECKey;
import java.security.spec.NamedParameterSpec;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Ed25519 密钥的配置文本解析与导出（T-ACCESS-180）。
 * <p>
 * 只用 Java 21 自带的 JCA，不引入第三方密码学库。线格式与 OpenSSL 互通：
 * 私钥是 PKCS#8 DER，公钥是 X.509 SubjectPublicKeyInfo DER，均以 Base64 书写；
 * 也接受 PEM 文本（忽略 {@code -----BEGIN/END-----} 首尾行与换行）。
 * </p>
 */
public final class Ed25519Keys {

    private static final String ALGORITHM = "Ed25519";
    private static final String ARMOR_PREFIX = "-----";

    private Ed25519Keys() {
    }

    /**
     * 解析签名私钥（仅 Gateway 持有）。
     *
     * @throws IllegalArgumentException 文本为空、不是 Base64／PEM，或 DER 结构不是 Ed25519 私钥
     */
    public static PrivateKey parsePrivateKey(String base64OrPem) {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(decode(base64OrPem, "private key")));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid Ed25519 private key", e);
        }
    }

    /**
     * 解析验签公钥（下游服务持有）。
     *
     * @throws IllegalArgumentException 文本为空、不是 Base64／PEM，或 DER 结构不是 Ed25519 公钥
     */
    public static PublicKey parsePublicKey(String base64OrPem) {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(decode(base64OrPem, "public key")));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid Ed25519 public key", e);
        }
    }

    /**
     * 解析公钥清单：{@code kid1=<公钥>,kid2=<公钥>}。清单里同时保留新旧两把即平滑轮换。
     * <p>
     * 空白清单返回空映射（验签侧据此对一切携带身份头的请求拒绝，由调用方决定是否在启动时拦截）；
     * 重复的 kid、非法的 kid 或解析失败的公钥一律抛出，启动即失败，不带着半份清单运行。
     * </p>
     */
    public static Map<String, PublicKey> parsePublicKeys(String entries) {
        Map<String, PublicKey> publicKeys = new LinkedHashMap<>();
        if (entries == null || entries.isBlank()) {
            return publicKeys;
        }
        for (String entry : entries.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            int assignment = entry.indexOf('=');
            // 约定的分隔符是 kid 后的第一个 '='；公钥 Base64 自身的填充 '=' 在其后，不受影响
            if (assignment <= 0) {
                throw new IllegalArgumentException("public key entry must be kid=<base64>");
            }
            String keyId = entry.substring(0, assignment).trim();
            if (!GatewayIdentityCredential.isValidKeyId(keyId)) {
                throw new IllegalArgumentException("public key entry has an invalid key id");
            }
            if (publicKeys.containsKey(keyId)) {
                throw new IllegalArgumentException("public key entry has a duplicate key id");
            }
            publicKeys.put(keyId, parsePublicKey(entry.substring(assignment + 1)));
        }
        return Collections.unmodifiableMap(publicKeys);
    }

    /**
     * 是否为 Ed25519 密钥。
     * <p>
     * 按 JCA 的命名参数判定，不看 {@link Key#getAlgorithm()}：JDK 自带提供者里 Ed25519 与 Ed448 的
     * 算法名同为 {@code EdDSA}，仅凭算法名拦不住 Ed448 密钥。
     * </p>
     */
    public static boolean isEd25519(Key key) {
        return key instanceof EdECKey edEcKey && edEcKey.getParams() != null
            && NamedParameterSpec.ED25519.getName().equals(edEcKey.getParams().getName());
    }

    private static byte[] decode(String base64OrPem, String description) {
        if (base64OrPem == null || base64OrPem.isBlank()) {
            throw new IllegalArgumentException("Ed25519 " + description + " is not configured");
        }
        StringBuilder body = new StringBuilder(base64OrPem.length());
        for (String line : base64OrPem.split("\\R")) {
            if (!line.stripLeading().startsWith(ARMOR_PREFIX)) {
                body.append(line.strip());
            }
        }
        try {
            // MIME 解码器容忍正文内的残留换行与空白
            return Base64.getMimeDecoder().decode(body.toString());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid Ed25519 " + description + " encoding", e);
        }
    }
}
