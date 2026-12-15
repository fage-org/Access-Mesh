package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;

/**
 * userinfo 端点的外层包装（T-ACCESS-183）：框架的端点过滤器把提供器抛出的任何非协议异常都包成
 * {@code invalid_request}，并把异常消息写进 {@code error_description}。验令牌状态阶段的存储故障由协议入口过滤器
 * 应答 503；进入提供器之后还要读授权记录与用户行，这一段在这里包起来：读不到可信结果时抛
 * {@code temporarily_unavailable}，由 {@link TenantUserInfoErrorHandler} 应答 503。
 */
final class TenantUserInfoAuthenticationProvider implements AuthenticationProvider {

    private static final Logger log = LoggerFactory.getLogger(TenantUserInfoAuthenticationProvider.class);

    private final AuthenticationProvider delegate;

    TenantUserInfoAuthenticationProvider(AuthenticationProvider delegate) {
        this.delegate = delegate;
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        try {
            return this.delegate.authenticate(authentication);
        }
        catch (TenantGateUnavailableException | OAuth2StateUnavailableException | DataAccessException unavailable) {
            // 状态读不到可信结果：不按「没发现问题」应答，也不让内部异常消息经框架的兜底分支回到调用方
            log.warn("OAUTH2_STATE_UNAVAILABLE endpoint=userinfo reason={} clientIp={}",
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.TEMPORARILY_UNAVAILABLE));
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return this.delegate.supports(authentication);
    }
}
