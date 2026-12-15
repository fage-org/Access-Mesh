package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.web.authentication.ClientSecretBasicAuthenticationConverter;
import org.springframework.security.web.authentication.AuthenticationConverter;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 令牌端点限流的主体标识（T-ACCESS-183）：取 Basic 认证头里的客户端标识时与客户端认证按同一规则解码。
 */
class TokenEndpointRateLimitFilterTest {

    /** 框架的 Basic 客户端认证转换器：限流主体必须与它解出的客户端标识一致。 */
    private static final AuthenticationConverter CLIENT_AUTHENTICATION = new ClientSecretBasicAuthenticationConverter();

    @Test
    @DisplayName("Basic 认证头里的客户端标识按表单编码解码：同一客户端的各种百分号编码形式落进同一个主体桶")
    void basicUsernameIsDecodedLikeTheClientAuthentication() {
        for (String encoded : List.of("victim", "v%69ctim", "%76ictim", "vi%63tim", "app%2D1", "app-1")) {
            MockHttpServletRequest request = basic(encoded);

            String authenticated = ((OAuth2ClientAuthenticationToken) CLIENT_AUTHENTICATION.convert(request))
                    .getPrincipal().toString();

            assertThat(TokenEndpointRateLimitFilter.clientId(request)).as("Basic 用户名 %s", encoded)
                    .isEqualTo(authenticated);
        }
    }

    @Test
    @DisplayName("没有 Basic 头、不是 Basic 方案或解不出来时取表单 client_id；都没有时归入空客户端桶")
    void requestsWithoutUsableBasicCredentialsFallBackToTheFormParameter() {
        MockHttpServletRequest bearer = new MockHttpServletRequest("POST", "/oauth2/acme/token");
        bearer.addHeader("Authorization", "Bearer token");
        bearer.setParameter("client_id", "spa");
        assertThat(TokenEndpointRateLimitFilter.clientId(bearer)).isEqualTo("spa");

        MockHttpServletRequest malformed = basic("%zz");
        assertThat(TokenEndpointRateLimitFilter.clientId(malformed)).isEmpty();

        MockHttpServletRequest undecodable = new MockHttpServletRequest("POST", "/oauth2/acme/token");
        undecodable.addHeader("Authorization", "Basic %%%not-base64%%%");
        undecodable.setParameter("client_id", "spa");
        assertThat(TokenEndpointRateLimitFilter.clientId(undecodable)).isEqualTo("spa");
    }

    @Test
    @DisplayName("表单 client_id 超过列宽（128）时归入同一个固定标识：限流键的长度不随输入增长")
    void oversizedClientIdIsFoldedIntoOneFixedIdentity() {
        String widest = "c".repeat(TokenEndpointRateLimitFilter.CLIENT_ID_MAX_LENGTH);
        MockHttpServletRequest boundary = new MockHttpServletRequest("POST", "/oauth2/acme/token");
        boundary.setParameter("client_id", widest);
        assertThat(TokenEndpointRateLimitFilter.clientId(boundary)).as("恰好 128 个字符仍是客户端标识本身")
                .isEqualTo(widest);

        // 固定标识本身超过列宽：不会与任何真实客户端落进同一个主体桶
        assertThat(TokenEndpointRateLimitFilter.OVERSIZED_CLIENT_ID.length())
                .isGreaterThan(TokenEndpointRateLimitFilter.CLIENT_ID_MAX_LENGTH);
        for (int length : List.of(129, 4_096)) {
            MockHttpServletRequest oversized = new MockHttpServletRequest("POST", "/oauth2/acme/token");
            oversized.setParameter("client_id", "x".repeat(length));
            assertThat(TokenEndpointRateLimitFilter.clientId(oversized)).as("client_id 长度 %d", length)
                    .isEqualTo(TokenEndpointRateLimitFilter.OVERSIZED_CLIENT_ID);
        }
    }

    private static MockHttpServletRequest basic(String clientId) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/acme/token");
        request.addHeader("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":secret").getBytes(StandardCharsets.UTF_8)));
        return request;
    }
}
