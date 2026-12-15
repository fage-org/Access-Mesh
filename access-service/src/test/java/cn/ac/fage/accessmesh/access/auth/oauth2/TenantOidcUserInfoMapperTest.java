package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationToken;

import java.util.Map;
import java.util.Set;

import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.CLIENT_PRINCIPAL;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.NOW;
import static cn.ac.fage.accessmesh.access.auth.oauth2.OAuth2TestFixtures.delegation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * userinfo 端点的声明组装（T-ACCESS-183）：{@code sub} 恒返回，其余标准声明按访问令牌已授权的范围分档开放。
 */
@ExtendWith(MockitoExtension.class)
class TenantOidcUserInfoMapperTest {

    @Mock
    private UserDomainService users;

    private TenantOidcUserInfoMapper mapper;

    @BeforeEach
    void bindTenant() {
        // @Mock 字段在实例化之后才注入，映射器要等那时再建
        mapper = new TenantOidcUserInfoMapper(users);
        TenantRequestContext.bind(new TenantRequestContext(1L, "acme", "https://access.example/oauth2/acme", 1L));
    }

    @AfterEach
    void unbindTenant() {
        TenantRequestContext.clear();
    }

    @Test
    @DisplayName("只有 openid：只返回 sub")
    void openidScopeReturnsSubjectOnly() {
        when(users.selectValidById(1L, 42L)).thenReturn(user("张三", "zhang.san", "zhang.san@example.com", "13800000000"));

        OidcUserInfo info = mapper.apply(context(Set.of("openid")));

        assertThat(info.getSubject()).isEqualTo("42");
        assertThat(info.getClaims()).containsOnlyKeys("sub");
    }

    @Test
    @DisplayName("profile、email、phone 各放开各自的声明；用户资料里为空的字段不出现")
    void claimsFollowGrantedScopes() {
        when(users.selectValidById(1L, 42L)).thenReturn(user("张三", "zhang.san", "zhang.san@example.com", " "));

        OidcUserInfo info = mapper.apply(context(Set.of("openid", "profile", "email", "phone")));

        assertThat(info.getClaims()).containsOnlyKeys("sub", StandardClaimNames.NAME, StandardClaimNames.PREFERRED_USERNAME,
                StandardClaimNames.EMAIL);
        assertThat(info.getClaims()).containsEntry(StandardClaimNames.NAME, "张三")
                .containsEntry(StandardClaimNames.PREFERRED_USERNAME, "zhang.san")
                .containsEntry(StandardClaimNames.EMAIL, "zhang.san@example.com");

        // 只给了 email：拿不到 profile 的声明
        assertThat(mapper.apply(context(Set.of("openid", "email"))).getClaims())
                .containsOnlyKeys("sub", StandardClaimNames.EMAIL);
    }

    @Test
    @DisplayName("用户不存在或已停用：invalid_token")
    void missingUserIsInvalidToken() {
        when(users.selectValidById(1L, 42L)).thenReturn(null);

        assertInvalidToken(() -> mapper.apply(context(Set.of("openid"))));
    }

    @Test
    @DisplayName("服务主体的 sub 是 client_id，解析不出用户 ID：不查库，invalid_token")
    void serviceSubjectIsInvalidTokenWithoutLookup() {
        assertInvalidToken(() -> mapper.apply(context(Set.of("openid"), "orders-api")));
        verifyNoInteractions(users);
    }

    private static void assertInvalidToken(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(OAuth2AuthenticationException.class)
                .satisfies(thrown -> assertThat(((OAuth2AuthenticationException) thrown).getError().getErrorCode())
                        .isEqualTo(OAuth2ErrorCodes.INVALID_TOKEN));
    }

    private OidcUserInfoAuthenticationContext context(Set<String> scopes) {
        return context(scopes, "42");
    }

    private OidcUserInfoAuthenticationContext context(Set<String> scopes, String principalName) {
        OAuth2AccessToken accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-1", NOW,
                NOW.plusSeconds(600), scopes);
        var bearer = new OAuth2AccessTokenAuthenticationToken(CLIENT, CLIENT_PRINCIPAL, accessToken);
        var authorization = "42".equals(principalName) ? delegation()
                : org.springframework.security.oauth2.server.authorization.OAuth2Authorization.from(delegation())
                        .principalName(principalName).build();
        return OidcUserInfoAuthenticationContext.with(new OidcUserInfoAuthenticationToken(bearer))
                .accessToken(accessToken).authorization(authorization).build();
    }

    private static SysUser user(String name, String username, String email, String phone) {
        SysUser user = new SysUser();
        user.setId(42L);
        user.setName(name);
        user.setUsername(username);
        user.setEmail(email);
        user.setPhone(phone);
        return user;
    }
}
