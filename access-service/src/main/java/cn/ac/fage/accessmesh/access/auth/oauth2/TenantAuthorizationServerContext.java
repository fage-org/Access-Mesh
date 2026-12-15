package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;

/**
 * 当前协议请求的授权服务器上下文：Issuer 取「对外地址 + 租户编码」，不取请求的 Host 与 scheme
 * （经 Gateway 转发后请求上是内网地址，T-ACCESS-183）。
 */
record TenantAuthorizationServerContext(String issuer, AuthorizationServerSettings settings)
        implements AuthorizationServerContext {

    @Override
    public String getIssuer() {
        return issuer;
    }

    @Override
    public AuthorizationServerSettings getAuthorizationServerSettings() {
        return settings;
    }
}
