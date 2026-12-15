package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * 协议层参数的取值校验（T-ACCESS-183）：对外地址与签名密钥没有默认值，缺失或不合法时在绑定时失败。
 */
class OAuth2ServerPropertiesTest {

    private static final String KEY = "k=MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQ";

    /** 漏写 kid= 前缀、直接放进清单的私钥材料（没有等号）。 */
    private static final String BARE_KEY = "MIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQ";

    @ParameterizedTest
    @ValueSource(strings = { "http://127.0.0.1:9100", "https://access.example.com", "https://access.example.com:8443" })
    @DisplayName("对外地址：http(s)://主机[:端口]")
    void issuerAcceptsPlainOrigin(String url) {
        assertThat(new OAuth2ServerProperties.Issuer(url).publicBaseUrl()).isEqualTo(url);
        assertThat(new OAuth2ServerProperties.Issuer("  " + url + "  ").publicBaseUrl()).as("首尾空白被去掉").isEqualTo(url);
        assertThat(new OAuth2ServerProperties.Issuer(url).issuerFor("acme")).isEqualTo(url + "/oauth2/acme");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "access.example.com", "ftp://access.example.com", "http://", "https://access.example.com/",
        "https://access.example.com/api", "https://user:pw@access.example.com",
        "https://access.example.com?x=1", "https://access.example.com#frag", "https://access.example.com:0",
        "https://access.example.com:70000", "https://access.example.com:abc" })
    @DisplayName("对外地址：缺协议、带路径、用户信息、查询串、片段或非法端口一律拒绝")
    void issuerRejectsAnythingButPlainOrigin(String url) {
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Issuer(url))
                .withMessageContaining("ACCESS_OAUTH2_PUBLIC_BASE_URL");
    }

    @Test
    @DisplayName("对外地址未配置：启动失败，消息指出环境变量")
    void issuerIsRequired() {
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Issuer(null))
                .withMessageContaining("ACCESS_OAUTH2_PUBLIC_BASE_URL").withMessageContaining("必填");
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Issuer("  "))
                .withMessageContaining("必填");
    }

    @Test
    @DisplayName("签名密钥：当前密钥排在清单第一；清单里每项须为 kid=<私钥>，kid 不重复，消息不回显私钥")
    void signingOrdersActiveKeyFirstAndValidatesEntries() {
        var signing = new OAuth2ServerProperties.Signing("2026-07", List.of("2026-01=" + KEY, "2026-07=" + KEY));
        assertThat(signing.keyMaterial().keySet()).containsExactly("2026-07", "2026-01");
        assertThat(signing.keyMaterial().get("2026-07")).isEqualTo(KEY);

        // 出错时只指出第几项：没有 kid= 前缀的项、标识不合格式的项，内容可能是私钥本身，不回显
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, "2026-01")))
                .withMessageContaining("keys 第 2 项").withMessageContaining("缺少 kid= 前缀");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, BARE_KEY)))
                .withMessageContaining("缺少 kid= 前缀").withMessageNotContaining(BARE_KEY);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, "bad kid=" + KEY)))
                .withMessageContaining("keys 第 2 项").withMessageContaining("kid 须为").withMessageNotContaining("bad kid")
                .withMessageNotContaining(KEY);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, "b=  ")))
                .withMessageContaining("keys 第 2 项").withMessageContaining("kid=b").withMessageContaining("缺少私钥材料");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, "a=" + KEY)))
                .withMessageContaining("kid 重复").withMessageContaining("a");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("a=b", List.of("a=" + KEY)))
                .withMessageContaining("active-kid 必须是");
    }

    @Test
    @DisplayName("签名密钥：当前密钥标识必填且必须在清单内，清单至少一项")
    void signingRequiresActiveKidWithinNonEmptyKeys() {
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Signing(null, List.of("a=" + KEY)))
                .withMessageContaining("active-kid 必须是");
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Signing("a", List.of()))
                .withMessageContaining("keys 至少配置一把私钥");
        assertThatIllegalArgumentException().isThrownBy(() -> new OAuth2ServerProperties.Signing("a", null))
                .withMessageContaining("keys 至少配置一把私钥");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties.Signing("b", List.of("a=" + KEY)))
                .withMessageContaining("active-kid 不在 keys 清单内").withMessageContaining("b");
        // 空白项被忽略，不影响清单
        assertThatCode(() -> new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY, " ", "")))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = { "/oauth2/consent", "https://app.example.com/oauth2/consent",
        "https://app.example.com/#/oauth2/consent", "http://localhost:5173/#/oauth2/consent" })
    @DisplayName("同意页地址：绝对地址或以 / 开头的路径")
    void consentPageAcceptsAbsolutePathOrUrl(String consentPage) {
        var properties = new OAuth2ServerProperties(new OAuth2ServerProperties.Issuer("https://access.example.com"),
                new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY)), "  " + consentPage + "  ");
        assertThat(properties.consentPage()).isEqualTo(consentPage);
    }

    @Test
    @DisplayName("同意页地址：留空表示用框架默认同意页；其它形态拒绝并指出环境变量")
    void consentPageIsOptional() {
        var issuer = new OAuth2ServerProperties.Issuer("https://access.example.com");
        var signing = new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY));
        assertThat(new OAuth2ServerProperties(issuer, signing, null).consentPage()).isNull();
        assertThat(new OAuth2ServerProperties(issuer, signing, "   ").consentPage()).isNull();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties(issuer, signing, "consent"))
                .withMessageContaining("ACCESS_OAUTH2_CONSENT_PAGE").withMessageContaining("当前值: consent");
    }

    @ParameterizedTest
    @ValueSource(strings = { "//evil.example/consent", "/\\evil.example/consent" })
    @DisplayName("同意页地址：以两个斜杠开头的路径会被浏览器当成协议相对地址带到别的主机，拒绝")
    void consentPageRejectsProtocolRelativePaths(String consentPage) {
        var issuer = new OAuth2ServerProperties.Issuer("https://access.example.com");
        var signing = new OAuth2ServerProperties.Signing("a", List.of("a=" + KEY));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OAuth2ServerProperties(issuer, signing, consentPage))
                .withMessageContaining("ACCESS_OAUTH2_CONSENT_PAGE");
    }
}
