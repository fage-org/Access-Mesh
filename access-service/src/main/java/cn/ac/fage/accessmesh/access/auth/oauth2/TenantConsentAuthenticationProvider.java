package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationConsentAuthenticationToken;

/**
 * 同意提交的外层包装（T-ACCESS-183）：同意提交是等待同意的那条授权记录上的一次状态转换（记住同意范围、签发授权码、
 * 去掉 {@code state}），这里给这一步加上授权记录的行锁。
 * <p>
 * 框架对这一步没有任何并发控制。同一个 {@code state} 的两次提交并发到达时（同意页双击、浏览器重试），两次都读到
 * 「还没有同意记录」，随后一条因主键冲突失败，或两枚授权码整行回写互相覆盖、先返回的那一枚兑换不了。
 * </p>
 * <p>
 * 按 {@code state} 锁行之后，先到的提交连同同意记录与授权码一起提交；后到的等锁释放，读到的是 {@code state}
 * 已经用掉，由框架按 {@code invalid_request} 拒绝。
 * </p>
 */
final class TenantConsentAuthenticationProvider implements AuthenticationProvider {

    static final OAuth2TokenType STATE = new OAuth2TokenType(OAuth2ParameterNames.STATE);

    private final AuthenticationProvider delegate;

    private final AuthorizationRowLock rowLock;

    TenantConsentAuthenticationProvider(AuthenticationProvider delegate, AuthorizationRowLock rowLock) {
        this.delegate = delegate;
        this.rowLock = rowLock;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        OAuth2AuthorizationConsentAuthenticationToken consent = (OAuth2AuthorizationConsentAuthenticationToken) authentication;
        return this.rowLock.withLock(consent.getState(), STATE, current -> this.delegate.authenticate(authentication));
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return OAuth2AuthorizationConsentAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
