package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * 未启用的授权类型的应答（T-ACCESS-183）：一律拒绝并回 RFC 6749 §5.2 的 {@code unsupported_grant_type}。
 * <p>
 * 框架在令牌端点上默认注册设备码与令牌交换两种授权的认证提供器，本服务不提供这两种授权。直接把提供器
 * 从清单里删掉的话，携带这两种 {@code grant_type} 的请求会落到 {@code ProviderNotFoundException}（应答 401），
 * 所以换成这个提供器——它对外给出的是协议规定的错误码。
 * </p>
 */
final class UnsupportedGrantAuthenticationProvider implements AuthenticationProvider {

    private final Class<? extends Authentication> type;

    private UnsupportedGrantAuthenticationProvider(Class<? extends Authentication> type) {
        this.type = type;
    }

    static UnsupportedGrantAuthenticationProvider forType(Class<? extends Authentication> type) {
        return new UnsupportedGrantAuthenticationProvider(type);
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.UNSUPPORTED_GRANT_TYPE));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return this.type.isAssignableFrom(authentication);
    }
}
