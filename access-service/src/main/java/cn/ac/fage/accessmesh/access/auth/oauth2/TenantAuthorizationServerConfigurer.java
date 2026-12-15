package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.Filter;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.server.authorization.web.OAuth2AuthorizationEndpointFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextHolderFilter;

/**
 * 把本服务的协议过滤器挂进授权服务器的过滤器链（T-ACCESS-183）。
 * <p>
 * 过滤器统一排在 {@code SecurityContextHolderFilter} 之后——先于授权服务器的全部端点过滤器。顺序：
 * </p>
 * <ol>
 *   <li>{@link TenantPathContextFilter}：校验租户路径、绑定租户上下文、改写 Issuer；</li>
 *   <li>{@link TenantDiscoveryFilter}：发现文档；</li>
 *   <li>{@link TokenEndpointRateLimitFilter}：令牌端点限流；</li>
 *   <li>{@link TenantAuthorizationEndpointAuthenticationFilter}：授权端点的用户认证桥接——必须早于框架的
 *       授权请求预校验过滤器，预校验时就会从安全上下文取当前用户。</li>
 * </ol>
 * <p>
 * 这几个过滤器在框架的响应头过滤器之前执行，它们直接写出的响应不经过响应头过滤器，禁止缓存的响应头
 * 由各响应自己写。
 * </p>
 */
public final class TenantAuthorizationServerConfigurer
        extends AbstractHttpConfigurer<TenantAuthorizationServerConfigurer, HttpSecurity> {

    /** 协议面不跟踪 Servlet 会话：授权成功时什么都不做。 */
    private static final SessionAuthenticationStrategy NO_SESSION_TRACKING = (authentication, request, response) -> {
    };

    private final Filter[] filters;

    TenantAuthorizationServerConfigurer(TenantPathContextFilter pathContext, TenantDiscoveryFilter discovery,
            TokenEndpointRateLimitFilter rateLimit, TenantAuthorizationEndpointAuthenticationFilter authentication) {
        this.filters = new Filter[] { pathContext, discovery, rateLimit, authentication };
    }

    @Override
    public void configure(HttpSecurity httpSecurity) {
        for (Filter filter : this.filters) {
            httpSecurity.addFilterAfter(postProcess(filter), SecurityContextHolderFilter.class);
        }
    }

    /**
     * 去掉授权端点上的 OIDC 会话跟踪。
     * <p>
     * 启用 OIDC 后，框架会在授权成功时创建 Servlet 会话并登记到会话注册表，用于注销端点与 {@code sid}/
     * {@code auth_time} 声明。本服务不提供注销端点，浏览器会话由 Sa-Token 承载，协议面不创建任何会话。
     * 框架只在初始化时给授权端点过滤器设置这套策略，没有公开的关闭入口；这条策略在过滤器链构建完成后
     * 换成空实现——链构建完成后才不再有框架代码改写它。
     * </p>
     * <p>
     * 不能靠替换 {@link HttpSecurity#objectPostProcessor} 在过滤器创建时改写：框架的配置器在加入构建器时
     * 已经拿到当时的那一个后处理器，之后替换构建器上的对象对它不起作用。
     * </p>
     */
    static void withoutServletSession(SecurityFilterChain filterChain) {
        boolean replaced = false;
        for (Filter filter : filterChain.getFilters()) {
            if (filter instanceof OAuth2AuthorizationEndpointFilter authorizationEndpoint) {
                authorizationEndpoint.setSessionAuthenticationStrategy(NO_SESSION_TRACKING);
                replaced = true;
            }
        }
        // 找不到授权端点过滤器意味着上游改了过滤器的构成：会话策略会原样生效，宁可启动失败
        if (!replaced) {
            throw new IllegalStateException("授权服务器的过滤器链里没有授权端点过滤器，无法关闭 OIDC 会话跟踪");
        }
    }
}
