package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.StandardClaimNames;
import org.springframework.security.oauth2.server.authorization.oidc.authentication.OidcUserInfoAuthenticationContext;

import java.util.Set;
import java.util.function.Function;

/**
 * userinfo 端点的声明组装（T-ACCESS-183）。
 * <p>
 * {@code sub} 恒返回（与 ID 令牌、访问令牌的 {@code sub} 相同，即用户 ID）；其余标准声明按访问令牌已授权的
 * 范围分档开放（OIDC Core §5.4 的范围约定）：{@code profile} → {@code name}、{@code preferred_username}，
 * {@code email} → {@code email}，{@code phone} → {@code phone_number}。可申请的范围由租户给客户端登记，
 * 租户没有给客户端登记 {@code phone} 时，该客户端拿不到手机号。
 * </p>
 */
final class TenantOidcUserInfoMapper implements Function<OidcUserInfoAuthenticationContext, OidcUserInfo> {

    private final UserDomainService users;

    TenantOidcUserInfoMapper(UserDomainService users) {
        this.users = users;
    }

    @Override
    public OidcUserInfo apply(OidcUserInfoAuthenticationContext context) {
        TenantRequestContext tenant = TenantRequestContext.require();
        long userId = parseId(context.getAuthorization().getPrincipalName());
        SysUser user = userId < 0 ? null
                : tenant.memo("user:" + userId, () -> users.selectValidById(tenant.tenantId(), userId));
        if (user == null) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN));
        }
        Set<String> scopes = context.getAccessToken().getScopes();
        OidcUserInfo.Builder claims = OidcUserInfo.builder().subject(String.valueOf(userId));
        if (scopes.contains(OidcScopes.PROFILE)) {
            claim(claims, StandardClaimNames.NAME, user.getName());
            claim(claims, StandardClaimNames.PREFERRED_USERNAME, user.getUsername());
        }
        if (scopes.contains(OidcScopes.EMAIL)) {
            claim(claims, StandardClaimNames.EMAIL, user.getEmail());
        }
        if (scopes.contains(OidcScopes.PHONE)) {
            claim(claims, StandardClaimNames.PHONE_NUMBER, user.getPhone());
        }
        return claims.build();
    }

    /** 用户资料里为空的字段不出现在响应里。 */
    private static void claim(OidcUserInfo.Builder claims, String name, String value) {
        if (value != null && !value.isBlank()) {
            claims.claim(name, value);
        }
    }

    private static long parseId(String value) {
        try {
            return Long.parseLong(value);
        }
        catch (NumberFormatException notAnId) {
            return -1;
        }
    }
}
