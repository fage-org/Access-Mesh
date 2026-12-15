package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessDeniedException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.access.tenant.service.domain.TenantDomainService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContextHolder;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 租户路径解析过滤器（T-ACCESS-183）：协议请求的唯一入口校验。
 * <p>
 * 请求路径必须恰为 {@code /oauth2/{tenantCode}/{端点}}：
 * </p>
 * <ol>
 *   <li>路径形态或端点不在清单内 → 404。Spring Authorization Server 在多 Issuer 模式下按
 *       「任意前缀 + 端点路径」匹配，不带租户段（{@code /oauth2/token}）或前面带杂散前缀的请求同样能进链，
 *       这里统一挡掉，只认 {@code /oauth2/} 之后的第一段为租户编码。</li>
 *   <li>租户编码查不到、或租户已停用 → 同样 404，不区分这两种情形；租户编码按半公开信息对待，
 *       协议入口不提供租户是否开通的探针。</li>
 *   <li>门禁无法建立可信状态（查租户或核对租户状态时 Redis 与数据库都读不到可信结果）→ 503，不放行。</li>
 *   <li>下游核对令牌状态时读不到可信结果（门禁、黑名单或存储故障，如 userinfo）→ 同样 503。</li>
 * </ol>
 * <p>
 * 通过后把租户事实绑定到当前线程，并把授权服务器上下文的 Issuer 改为「对外地址 + /oauth2/{tenantCode}」。
 * 框架自己的上下文过滤器排在本过滤器之前、从请求的 scheme/Host/port 推导 Issuer；经 Gateway 转发后那是
 * 内网地址，所以必须在这里改写。
 * </p>
 */
public final class TenantPathContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantPathContextFilter.class);

    /** 提供的协议端点（相对租户路径）。框架自带的其他端点（OIDC 注销、动态注册等）不在清单内。 */
    static final Set<String> ENDPOINTS = Set.of(
            ".well-known/openid-configuration", "authorize", "token", "revoke", "introspect", "userinfo", "jwks");

    /** 租户编码取值与租户开通入口一致（{@code TenantCreateReq}）：小写字母开头，小写字母、数字与连字符。 */
    private static final Pattern REQUEST_PATH = Pattern.compile("^/oauth2/([a-z][a-z0-9-]{0,63})/(\\S+)$");

    private final TenantDomainService tenants;

    private final TenantAccessGuard accessGuard;

    private final OAuth2ServerProperties properties;

    private final AuthorizationServerSettings settings;

    public TenantPathContextFilter(TenantDomainService tenants, TenantAccessGuard accessGuard,
                                    OAuth2ServerProperties properties, AuthorizationServerSettings settings) {
        this.tenants = tenants;
        this.accessGuard = accessGuard;
        this.properties = properties;
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (!contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        Matcher matcher = REQUEST_PATH.matcher(path);
        if (!matcher.matches() || !ENDPOINTS.contains(matcher.group(2))) {
            OAuth2ProtocolResponses.notFound(response);
            return;
        }
        SysTenant tenant;
        try {
            tenant = tenants.findByCode(matcher.group(1));
        }
        catch (DataAccessException unavailable) {
            // 按租户编码查租户时数据库读不到可信结果：与核对租户状态失败同样处理，不放行也不变成服务器错误
            log.warn("OAUTH2_TENANT_GATE_UNAVAILABLE tenantCode={} reason={} clientIp={}", matcher.group(1),
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            OAuth2ProtocolResponses.unavailable(response);
            return;
        }
        if (tenant == null) {
            OAuth2ProtocolResponses.notFound(response);
            return;
        }
        long sessionEpoch;
        try {
            sessionEpoch = accessGuard.requireEnabled(tenant.getId()).sessionEpoch();
        }
        catch (TenantAccessDeniedException denied) {
            OAuth2ProtocolResponses.notFound(response);
            return;
        }
        catch (TenantGateUnavailableException unavailable) {
            log.warn("OAUTH2_TENANT_GATE_UNAVAILABLE tenantId={} reason={} clientIp={}", tenant.getId(),
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            OAuth2ProtocolResponses.unavailable(response);
            return;
        }

        TenantRequestContext context = new TenantRequestContext(tenant.getId(), tenant.getCode(),
                properties.issuer().issuerFor(tenant.getCode()), sessionEpoch);
        TenantRequestContext.bind(context);
        try {
            AuthorizationServerContextHolder.setContext(new TenantAuthorizationServerContext(context.issuer(), settings));
            chain.doFilter(request, response);
        }
        catch (TenantGateUnavailableException | OAuth2StateUnavailableException | DataAccessException unavailable) {
            // userinfo 在资源服务器过滤器里核对状态，那条链上没有协议错误出口：在这里按无法判定应答 503。
            // 兑换、刷新、自省与撤销各自把这些异常翻译成协议错误，到不了这里。
            log.warn("OAUTH2_STATE_UNAVAILABLE endpoint={} reason={} clientIp={}", matcher.group(2),
                    unavailable.getClass().getSimpleName(), AuthFailureLog.clientIp());
            if (response.isCommitted()) {
                throw unavailable;
            }
            OAuth2ProtocolResponses.unavailable(response);
        }
        finally {
            TenantRequestContext.clear();
            AuthorizationServerContextHolder.resetContext();
        }
    }
}
