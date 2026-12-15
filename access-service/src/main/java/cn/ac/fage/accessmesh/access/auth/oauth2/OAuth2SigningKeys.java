package cn.ac.fage.accessmesh.access.auth.oauth2;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 访问令牌与 ID 令牌的 RS256 签名密钥（T-ACCESS-183）。
 * <p>
 * 全平台共用一组密钥对：所有密钥的公钥都进入 JWKS 供资源方验签，只有配置的当前密钥用于签发。
 * 各租户的隔离靠 Issuer 与 {@code tid} 声明，不靠按租户分密钥。私钥只在启动时读取一次并留在内存里。
 * </p>
 */
public final class OAuth2SigningKeys {

    /** 低于这个长度的 RSA 密钥不具备可接受的签名强度。 */
    private static final int MIN_RSA_BITS = 2048;

    private static final Pattern PEM_BODY =
            Pattern.compile("-----BEGIN ([A-Z ]+)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----");

    private OAuth2SigningKeys() {
    }

    /** 按配置清单构建 JWKS 来源；任一密钥解析不出合法的 RSA 私钥时抛出 {@link IllegalArgumentException}。 */
    public static JWKSource<SecurityContext> jwkSource(OAuth2ServerProperties.Signing signing) {
        List<JWK> keys = new ArrayList<>();
        for (Map.Entry<String, String> entry : signing.keyMaterial().entrySet()) {
            keys.add(rsaKey(entry.getKey(), entry.getValue()));
        }
        return new ImmutableJWKSet<>(new JWKSet(keys));
    }

    static RSAKey rsaKey(String kid, String material) {
        String failure = "access.oauth2.server.signing.keys 的 kid=" + kid + "：";
        try {
            byte[] der = readDer(material, failure);
            byte[] pkcs8 = isPkcs1(der) ? wrapPkcs1InPkcs8(der) : der;
            KeyFactory factory = KeyFactory.getInstance("RSA");
            RSAPrivateKey privateKey = (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            if (!(privateKey instanceof RSAPrivateCrtKey crt)) {
                throw new IllegalArgumentException(failure + "不是标准 RSA 私钥（缺少公开指数与模数）");
            }
            if (crt.getModulus().bitLength() < MIN_RSA_BITS) {
                throw new IllegalArgumentException(failure + "RSA 密钥长度不足 " + MIN_RSA_BITS + " 位");
            }
            RSAPublicKey publicKey = (RSAPublicKey) factory.generatePublic(
                    new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
            return new RSAKey.Builder(publicKey)
                    .privateKey(privateKey)
                    .keyID(kid)
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();
        }
        catch (IllegalArgumentException exception) {
            throw exception;
        }
        catch (Exception exception) {
            // 异常信息只带失败原因：Base64 或 DER 的报错不会回显密钥材料，这里也不补
            throw new IllegalArgumentException(failure + "无法解析为 RSA 私钥（" + exception.getClass().getSimpleName() + "）");
        }
    }

    /** 把配置里的私钥材料读成 DER 字节：PEM 文本取其正文，否则整段按 Base64 解码。 */
    private static byte[] readDer(String material, String failure) {
        String text;
        if (material.startsWith("file:")) {
            Path path = Path.of(material.substring("file:".length()));
            if (!Files.isRegularFile(path)) {
                throw new IllegalArgumentException(failure + "找不到私钥文件 " + path);
            }
            try {
                text = Files.readString(path, StandardCharsets.UTF_8);
            }
            catch (IOException exception) {
                throw new IllegalArgumentException(failure + "读不到私钥文件 " + path);
            }
        }
        else {
            text = material;
        }
        Matcher pem = PEM_BODY.matcher(text);
        String base64 = pem.find() ? pem.group(2) : text;
        try {
            return Base64.getDecoder().decode(base64.replaceAll("\\s", ""));
        }
        catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(failure + "私钥材料既不是 PEM，也不是合法的 Base64");
        }
    }

    /**
     * DER 是否为 PKCS#1（{@code SEQUENCE { INTEGER 版本, INTEGER 模数, … }}）：版本整数之后直接是模数；
     * PKCS#8 在版本之后是一个算法标识符 {@code SEQUENCE}。RSA 私钥远超 255 字节，外层长度恒为 {@code 82 xx xx}。
     */
    static boolean isPkcs1(byte[] der) {
        return der != null && der.length > 8
                && (der[0] & 0xFF) == 0x30 && (der[1] & 0xFF) == 0x82
                && (der[4] & 0xFF) == 0x02 && (der[5] & 0xFF) == 0x01 && der[6] == 0x00
                && (der[7] & 0xFF) == 0x02;
    }

    /**
     * PKCS#1 是裸 RSA 结构，Java 只认 PKCS#8；按 PKCS#8 的固定外层包一层：
     * {@code SEQUENCE { INTEGER 0, SEQUENCE { OID rsaEncryption, NULL }, OCTET STRING <PKCS#1> }}。
     */
    static byte[] wrapPkcs1InPkcs8(byte[] pkcs1) {
        byte[] version = {0x02, 0x01, 0x00};
        byte[] algorithm = {0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86,
                (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00};
        byte[] privateKey = wrap((byte) 0x04, pkcs1);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.writeBytes(version);
        content.writeBytes(algorithm);
        content.writeBytes(privateKey);
        return wrap((byte) 0x30, content.toByteArray());
    }

    /** DER 长度前缀：不足 128 字节用一个长度字节，否则用一个「0x80 + 长度字节数」再加大端长度（最短字节数）。 */
    static byte[] wrap(byte tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int length = content.length;
        if (length < 0x80) {
            out.write(length);
        }
        else {
            // 长度按位数折算成最少的字节数：BigInteger.toByteArray() 带符号位，128～255 会多出一个前导零
            int bytes = (Integer.SIZE - Integer.numberOfLeadingZeros(length) + 7) / 8;
            out.write(0x80 | bytes);
            for (int shift = (bytes - 1) * 8; shift >= 0; shift -= 8) {
                out.write((length >>> shift) & 0xFF);
            }
        }
        out.writeBytes(content);
        return out.toByteArray();
    }
}
