package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * 授权类型取值的解析与写校验（T-ACCESS-183）：协议层只提供三种授权类型，{@code password} 已淘汰。
 */
class OAuth2GrantTypesTest {

    @Test
    @DisplayName("解析：去空白、丢空项与重复项、保持顺序；null 与空白串解析为空")
    void parseNormalizesAndKeepsOrder() {
        assertThat(OAuth2GrantTypes.parse(" authorization_code , refresh_token ,, authorization_code, "))
            .containsExactly("authorization_code", "refresh_token");
        assertThat(OAuth2GrantTypes.parse(null)).isEmpty();
        assertThat(OAuth2GrantTypes.parse(" , ")).isEmpty();
    }

    @Test
    @DisplayName("协议层只认三种授权类型")
    void onlyThreeGrantTypesAreSupported() {
        assertThat(OAuth2GrantTypes.isSupported("authorization_code")).isTrue();
        assertThat(OAuth2GrantTypes.isSupported("client_credentials")).isTrue();
        assertThat(OAuth2GrantTypes.isSupported("refresh_token")).isTrue();
        assertThat(OAuth2GrantTypes.isSupported("password")).isFalse();
        assertThat(OAuth2GrantTypes.isSupported("implicit")).isFalse();
        assertThat(OAuth2GrantTypes.isSupported("AUTHORIZATION_CODE")).as("大小写不归一").isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = { "password", "authorization_code,password", "password,refresh_token" })
    @DisplayName("含 password 的取值被拒绝，消息点明已淘汰")
    void passwordGrantIsRetired(String grantTypes) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.CONFIDENTIAL, grantTypes))
            .withMessageContaining("password 授权模式已淘汰");
    }

    @ParameterizedTest
    @ValueSource(strings = { "implicit", "authorization_code,urn:ietf:params:oauth:grant-type:device_code", "authorization code" })
    @DisplayName("未提供的授权类型被拒绝，消息带上取值")
    void unsupportedGrantIsRejected(String grantTypes) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.CONFIDENTIAL, grantTypes))
            .withMessageContaining("不支持的授权类型");
    }

    @ParameterizedTest
    @ValueSource(strings = { "", " ", ",", " , ," })
    @DisplayName("空取值被拒绝")
    void emptyGrantTypesIsRejected(String grantTypes) {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.CONFIDENTIAL, grantTypes))
            .withMessageContaining("grantTypes 不能为空");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.CONFIDENTIAL, null))
            .withMessageContaining("grantTypes 不能为空");
    }

    @Test
    @DisplayName("client_credentials 仅机密客户端可用；公开客户端只能登记用户委托的两种")
    void clientCredentialsRequiresConfidentialClient() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.PUBLIC, "authorization_code,client_credentials"))
            .withMessageContaining("client_credentials 仅机密客户端可用");
        assertThatCode(() -> OAuth2GrantTypes.validate(
            OAuth2GrantTypes.CONFIDENTIAL, "authorization_code,refresh_token,client_credentials"))
            .doesNotThrowAnyException();
        assertThatCode(() -> OAuth2GrantTypes.validate(OAuth2GrantTypes.PUBLIC, "authorization_code,refresh_token"))
            .doesNotThrowAnyException();
    }
}
