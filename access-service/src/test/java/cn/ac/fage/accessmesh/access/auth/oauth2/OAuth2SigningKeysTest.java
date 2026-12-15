package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.it.OAuth2TestSigningKeys;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * RS256 签名密钥的解析与轮换（T-ACCESS-183）：私钥材料的几种形态都要能读，坏材料在启动时失败且不回显密钥；
 * 轮换期间只有当前密钥签发，清单里每一把密钥签过的令牌都能验签。
 */
class OAuth2SigningKeysTest {

    private static final byte[] PKCS8_BYTES = Base64.getDecoder().decode(OAuth2TestSigningKeys.PRIVATE_KEY);

    /** 从 PKCS#8 里取出 PKCS#1 正文：跳过版本、算法标识符与 OCTET STRING 长度前缀（共 26 字节）。 */
    private static byte[] pkcs1Of(byte[] pkcs8) {
        assertThat(pkcs8[22] & 0xFF).as("OCTET STRING 标记").isEqualTo(0x04);
        return Arrays.copyOfRange(pkcs8, 26, pkcs8.length);
    }

    @Test
    @DisplayName("PKCS#1 与 PKCS#8 按 DER 结构区分，PKCS#1 包回 PKCS#8 后与原字节一致")
    void pkcs1IsDetectedAndWrappedBackIntoPkcs8() {
        byte[] pkcs1 = pkcs1Of(PKCS8_BYTES);
        assertThat(OAuth2SigningKeys.isPkcs1(pkcs1)).isTrue();
        assertThat(OAuth2SigningKeys.isPkcs1(PKCS8_BYTES)).isFalse();
        assertThat(OAuth2SigningKeys.isPkcs1(null)).isFalse();
        assertThat(OAuth2SigningKeys.isPkcs1(new byte[] { 0x30, (byte) 0x82 })).isFalse();
        assertThat(OAuth2SigningKeys.wrapPkcs1InPkcs8(pkcs1)).isEqualTo(PKCS8_BYTES);
    }

    @Test
    @DisplayName("DER 长度前缀按最短字节数编码：各分界长度都不带多余的前导零")
    void derLengthIsEncodedMinimally() {
        assertLengthPrefix(0, 0x00);
        assertLengthPrefix(127, 0x7F);
        // 128～255：一个长度字节（0x81）加一个数据字节；按带符号整数取字节会多出一个前导零
        assertLengthPrefix(128, 0x81, 0x80);
        assertLengthPrefix(255, 0x81, 0xFF);
        assertLengthPrefix(256, 0x82, 0x01, 0x00);
        assertLengthPrefix(32767, 0x82, 0x7F, 0xFF);
        assertLengthPrefix(32768, 0x82, 0x80, 0x00);
        assertLengthPrefix(65535, 0x82, 0xFF, 0xFF);
        assertLengthPrefix(65536, 0x83, 0x01, 0x00, 0x00);
    }

    private static void assertLengthPrefix(int length, int... prefix) {
        byte[] wrapped = OAuth2SigningKeys.wrap((byte) 0x04, new byte[length]);
        int[] actual = new int[prefix.length];
        for (int index = 0; index < prefix.length; index++) {
            actual[index] = wrapped[index + 1] & 0xFF;
        }
        assertThat(actual).as("内容长度 %d 的长度前缀", length).containsExactly(prefix);
        assertThat(wrapped.length).as("标记、长度前缀与内容合计").isEqualTo(1 + prefix.length + length);
    }

    @Test
    @DisplayName("PKCS#8 Base64、PKCS#1 Base64、PEM 文本、file: 指向的 PEM 文件：四种形态读出同一把密钥")
    void acceptsEverySupportedMaterialShape(@TempDir Path directory) throws Exception {
        String pkcs8Base64 = OAuth2TestSigningKeys.PRIVATE_KEY;
        String pkcs1Base64 = Base64.getEncoder().encodeToString(pkcs1Of(PKCS8_BYTES));
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + pkcs8Base64.replaceAll("(.{64})", "$1\n") + "\n-----END PRIVATE KEY-----\n";
        Path pemFile = directory.resolve("signing.pem");
        Files.writeString(pemFile, pem, StandardCharsets.UTF_8);

        var expected = OAuth2SigningKeys.rsaKey("k", pkcs8Base64);
        for (String material : List.of(pkcs8Base64, pkcs1Base64, pem, "file:" + pemFile)) {
            var key = OAuth2SigningKeys.rsaKey("k", material);
            assertThat(key.toRSAPublicKey().getModulus())
                    .as("材料形态：%s…", material.substring(0, Math.min(24, material.length())))
                    .isEqualTo(expected.toRSAPublicKey().getModulus());
            assertThat(key.getKeyID()).isEqualTo("k");
            assertThat(key.getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
            assertThat(key.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
            assertThat(key.isPrivate()).isTrue();
        }
    }

    @Test
    @DisplayName("坏材料在解析时失败：消息带 kid 与原因，不回显密钥材料")
    void rejectsMalformedMaterialWithoutEchoingIt() throws Exception {
        String notBase64 = "not-base64@@";
        String garbageDer = Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8));
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        String shortKey = Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        String notRsa = Base64.getEncoder().encodeToString(ec.generateKeyPair().getPrivate().getEncoded());
        String missingFile = "file:" + Path.of("target", "no-such-signing-key.pem").toAbsolutePath().toString().replace('\\', '/');

        assertRejected("not-base64", notBase64, "既不是 PEM，也不是合法的 Base64");
        assertRejected("garbage", garbageDer, "无法解析为 RSA 私钥");
        assertRejected("short", shortKey, "RSA 密钥长度不足 2048 位");
        assertRejected("ec", notRsa, "无法解析为 RSA 私钥");
        // 文件路径不是密钥材料，可以出现在消息里
        assertThatIllegalArgumentException().isThrownBy(() -> OAuth2SigningKeys.rsaKey("file", missingFile))
                .withMessageContaining("kid=file").withMessageContaining("找不到私钥文件");
    }

    @Test
    @DisplayName("轮换：清单里多把密钥时由 kid 指定签发密钥，每把密钥签过的令牌都能凭同一份 JWKS 验签")
    void activeKeySignsAndEveryListedKeyVerifies() throws Exception {
        var rotatedIn = OAuth2TestSigningKeys.generate("2026-07");
        var properties = new OAuth2ServerProperties.Signing("2026-07",
                List.of("2026-01=" + OAuth2TestSigningKeys.PRIVATE_KEY, rotatedIn.entry()));
        // 当前密钥排在清单第一
        assertThat(properties.keyMaterial().keySet()).containsExactly("2026-07", "2026-01");

        JWKSource<SecurityContext> jwkSource = OAuth2SigningKeys.jwkSource(properties);
        List<JWK> jwks = jwkSource.get(new JWKSelector(
                new JWKMatcher.Builder().keyUses(KeyUse.SIGNATURE, null).algorithms(JWSAlgorithm.RS256, null).build()),
                null);
        assertThat(jwks).extracting(JWK::getKeyID).containsExactlyInAnyOrder("2026-01", "2026-07");

        NimbusJwtEncoder encoder = new NimbusJwtEncoder(jwkSource);
        JwtDecoder decoder = NimbusJwtDecoder.withJwkSource(jwkSource).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        Instant now = Instant.now();
        Jwt issued = encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId("2026-07").build(),
                JwtClaimsSet.builder().issuer("https://access.example/oauth2/acme").subject("42")
                        .issuedAt(now).expiresAt(now.plusSeconds(600)).id("jti-1").build()));
        assertThat(issued.getHeaders().get("kid")).isEqualTo("2026-07");
        assertThat(decoder.decode(issued.getTokenValue()).getSubject()).isEqualTo("42");

        // 旧密钥签过、还没到期的令牌在轮换后仍然验签通过
        JWSSigner oldSigner = new RSASSASigner(OAuth2TestSigningKeys.parse(OAuth2TestSigningKeys.PRIVATE_KEY));
        SignedJWT signedByOldKey = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("2026-01").build(),
                new JWTClaimsSet.Builder().issuer("https://access.example/oauth2/acme").subject("42")
                        .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(600))).jwtID("jti-0")
                        .build());
        signedByOldKey.sign(oldSigner);
        assertThat(decoder.decode(signedByOldKey.serialize()).getId()).isEqualTo("jti-0");
    }

    @Test
    @DisplayName("yml 里的测试密钥与 Java 常量一致：单测上下文与容器上下文签出的令牌可互相验签")
    void yamlFixtureMatchesJavaConstant() throws Exception {
        String yaml;
        try (var in = getClass().getResourceAsStream("/application-test.yml")) {
            assertThat(in).as("application-test.yml").isNotNull();
            yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(yaml).contains("ACCESS_OAUTH2_SIGNING_KEYS: \"" + OAuth2TestSigningKeys.SIGNING_KEYS + "\"");
        assertThat(yaml).contains("ACCESS_OAUTH2_SIGNING_ACTIVE_KID: " + OAuth2TestSigningKeys.KID);
        assertThat(yaml).contains("ACCESS_OAUTH2_PUBLIC_BASE_URL: " + OAuth2TestSigningKeys.PUBLIC_BASE_URL);
        var key = OAuth2SigningKeys.rsaKey(OAuth2TestSigningKeys.KID, OAuth2TestSigningKeys.PRIVATE_KEY);
        assertThat(key.toRSAPublicKey().getModulus().bitLength()).as("测试密钥满足最小长度").isGreaterThanOrEqualTo(2048);
    }

    /** 消息带 kid 与原因；密钥材料本身不出现在消息里（文件路径不是密钥，可以出现）。 */
    private static void assertRejected(String kid, String material, String reason) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> OAuth2SigningKeys.rsaKey(kid, material))
                .withMessageContaining("kid=" + kid)
                .withMessageContaining(reason)
                .withMessageNotContaining(material.substring(0, Math.min(material.length(), 24)));
    }
}
