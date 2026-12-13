package cn.ac.fage.accessmesh.perm.common.security;

import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Outcome;
import cn.ac.fage.accessmesh.perm.common.security.GatewayIdentityVerifier.Presentation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Ed25519 密钥配置文本解析锁（T-ACCESS-180）：与 OpenSSL 导出格式互通、容忍 PEM 排版、
 * 公私钥不可混用，公钥清单语法严格且报错不带密钥材料。
 */
class Ed25519KeysTest {

    /** PKCS#8（Ed25519 私钥）与 X.509 SubjectPublicKeyInfo（Ed25519 公钥）固定头字节的 Base64 前缀。 */
    private static final String PRIVATE_KEY_PREFIX = "MC4CAQAwBQYDK2VwBCIEI";
    private static final String PUBLIC_KEY_PREFIX = "MCowBQYDK2VwAyEA";
    /** 一把 Ed25519 公钥的 Base64（公开材料，测试专用）：正文同时含 {@code +} 与 {@code /}。 */
    private static final String PUBLIC_KEY_WITH_URL_UNSAFE_CHARACTERS =
        "MCowBQYDK2VwAyEA0y+yscP7anID/WtkjifCghaKLsVHCUc2ASStS+aDYCs=";

    /** 测试侧的密钥导出（标准 Base64，带填充）；生产代码不提供导出方法，配置文本由部署方用 OpenSSL 生成。 */
    private static String base64(Key key) {
        return Base64.getEncoder().encodeToString(key.getEncoded());
    }

    private static KeyPair keyPair() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String pem(String label, String base64) {
        String wrapped = base64.replaceAll("(.{64})", "$1\n").strip();
        return "-----BEGIN " + label + "-----\n" + wrapped + "\n-----END " + label + "-----\n";
    }

    @Test
    @DisplayName("导出的 Base64 可原样解析回密钥，形态与 OpenSSL 的 DER 导出一致")
    void shouldRoundTrip_whenExportedAsBase64() {
        KeyPair keyPair = keyPair();
        String privateBase64 = base64(keyPair.getPrivate());
        String publicBase64 = base64(keyPair.getPublic());

        assertThat(Ed25519Keys.parsePrivateKey(privateBase64)).isEqualTo(keyPair.getPrivate());
        assertThat(Ed25519Keys.parsePublicKey(publicBase64)).isEqualTo(keyPair.getPublic());
        // `openssl genpkey -algorithm ed25519 -outform DER | base64 -w0` 与 `openssl pkey -pubout -outform DER | base64 -w0` 的输出即此形态
        assertThat(privateBase64).startsWith(PRIVATE_KEY_PREFIX).hasSize(64);
        assertThat(publicBase64).startsWith(PUBLIC_KEY_PREFIX).hasSize(60);
    }

    @Test
    @DisplayName("PEM 文本：首尾行、换行、缩进与 CRLF 均被容忍")
    void shouldParse_whenKeyIsPem() {
        KeyPair keyPair = keyPair();
        String privatePem = pem("PRIVATE KEY", base64(keyPair.getPrivate()));
        String publicPem = pem("PUBLIC KEY", base64(keyPair.getPublic()));

        assertThat(Ed25519Keys.parsePrivateKey(privatePem)).isEqualTo(keyPair.getPrivate());
        assertThat(Ed25519Keys.parsePrivateKey(privatePem.replace("\n", "\r\n"))).isEqualTo(keyPair.getPrivate());
        assertThat(Ed25519Keys.parsePrivateKey("  " + privatePem.replace("\n", "\n    ")))
            .isEqualTo(keyPair.getPrivate());
        assertThat(Ed25519Keys.parsePublicKey(publicPem)).isEqualTo(keyPair.getPublic());
    }

    @Test
    @DisplayName("公私钥不可混用；空值、乱码、含 URL 安全专用字符的写法在解析时失败")
    void shouldReject_whenKeyTextIsWrongKindOrGarbage() {
        KeyPair keyPair = keyPair();
        String publicBase64 = base64(keyPair.getPublic());
        String privateBase64 = base64(keyPair.getPrivate());
        // URL 安全写法须与标准写法确实不同才能作为反例：取正文含 / + 的固定公钥。
        // 随机公钥约四分之一不含这两个字符，其 URL 安全写法与标准写法逐字相同、本就该解析成功
        String urlAlphabet = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(Ed25519Keys.parsePublicKey(PUBLIC_KEY_WITH_URL_UNSAFE_CHARACTERS).getEncoded());

        assertThat(urlAlphabet).isNotEqualTo(PUBLIC_KEY_WITH_URL_UNSAFE_CHARACTERS.strip());

        for (String rejected : Arrays.asList(publicBase64, "", "   ", null, "not*base64*at*all")) {
            assertThatThrownBy(() -> Ed25519Keys.parsePrivateKey(rejected))
                .as("private key text: %s", rejected).isInstanceOf(IllegalArgumentException.class);
        }
        for (String rejected : Arrays.asList(privateBase64, "", "   ", null, "not*base64*at*all", urlAlphabet)) {
            assertThatThrownBy(() -> Ed25519Keys.parsePublicKey(rejected))
                .as("public key text: %s", rejected).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("公钥清单：kid=<公钥> 逗号分隔，保持书写次序；空白清单即空映射；结果不可修改")
    void shouldParseList_whenEntriesAreWellFormed() {
        KeyPair first = keyPair();
        KeyPair second = keyPair();
        String entries = "k-2026.01 = " + base64(first.getPublic()) + " ,\n"
            + "k_02=" + pem("PUBLIC KEY", base64(second.getPublic())) + ",";

        Map<String, PublicKey> publicKeys = Ed25519Keys.parsePublicKeys(entries);

        assertThat(publicKeys.keySet()).containsExactly("k-2026.01", "k_02");
        assertThat(publicKeys.get("k-2026.01")).isEqualTo(first.getPublic());
        assertThat(publicKeys.get("k_02")).isEqualTo(second.getPublic());
        assertThat(Ed25519Keys.parsePublicKeys(null)).isEmpty();
        assertThat(Ed25519Keys.parsePublicKeys("  ")).isEmpty();
        assertThatThrownBy(() -> publicKeys.put("x", first.getPublic()))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("公钥清单语法错误（重复标识、非法标识、缺分隔符、公钥损坏）：解析失败且报错不带密钥材料")
    void shouldRejectList_whenAnyEntryIsInvalid() {
        String publicKey = base64(keyPair().getPublic());
        List<String> invalidEntries = List.of(
            "k1=" + publicKey + ",k1=" + publicKey,
            "bad kid=" + publicKey,
            "=" + publicKey,
            publicKey,
            "k1=" + Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4}),
            "k1=" + base64(keyPair().getPrivate()));

        for (String entries : invalidEntries) {
            assertThatThrownBy(() -> Ed25519Keys.parsePublicKeys(entries))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining(publicKey);
        }
        assertThatThrownBy(() -> Ed25519Keys.parsePublicKeys("k1=" + publicKey + ", k1=" + publicKey))
            .hasMessageContaining("duplicate key id");
        assertThatThrownBy(() -> Ed25519Keys.parsePublicKeys("bad kid=" + publicKey))
            .hasMessageContaining("invalid key id");
    }

    @Test
    @DisplayName("密钥标识字符集：能安全放进 HTTP 头，且不是清单语法的分隔符")
    void shouldBoundKeyIdCharset_whenValidated() {
        assertThat(Arrays.stream(new String[]{"k1", "2026-12.rotate_01", "a".repeat(64)})
            .allMatch(GatewayIdentityCredential::isValidKeyId)).isTrue();
        assertThat(Arrays.stream(new String[]{null, "", "bad kid", "a,b", "a=b", "a:b", "中文", "a".repeat(65), "a" + (char) 10 + "b"})
            .noneMatch(GatewayIdentityCredential::isValidKeyId)).isTrue();
    }

    @Test
    @DisplayName("经配置文本往返的密钥仍能签发与验签")
    void shouldStillSignAndVerify_whenKeysTravelThroughConfigText() {
        KeyPair keyPair = keyPair();
        GatewayIdentitySigner signer = new GatewayIdentitySigner("k1",
            Ed25519Keys.parsePrivateKey(pem("PRIVATE KEY", base64(keyPair.getPrivate()))),
            Duration.ofSeconds(60), Clock.systemUTC());
        GatewayIdentityVerifier verifier = new GatewayIdentityVerifier(
            Ed25519Keys.parsePublicKeys("k1=" + base64(keyPair.getPublic())),
            "access-service", 300, Clock.systemUTC());
        GatewayIdentitySigner.Issued issued = signer.issue("1", "100", "LOCAL_USER", "access-service",
            "POST", "/api/access/user/list", "10.0.0.1");

        assertThat(verifier.verify(new Presentation("1", "100", "LOCAL_USER", issued.keyId(),
            Long.toString(issued.expiresAt()), issued.signature(), "POST", "/api/access/user/list", "10.0.0.1")))
            .isEqualTo(Outcome.ACCEPTED);
        assertThat(pem("PUBLIC KEY", base64(keyPair.getPublic())).lines()
            .filter(line -> !line.startsWith("-----")).collect(Collectors.joining("")))
            .isEqualTo(base64(keyPair.getPublic()));
    }
}
