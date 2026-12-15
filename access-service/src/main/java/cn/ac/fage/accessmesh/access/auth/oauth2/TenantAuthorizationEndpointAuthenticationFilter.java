package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * 授权端点的用户认证桥接过滤器（T-ACCESS-183）：授权码请求与同意提交到达框架之前，把租户浏览器会话
 * 换成 Spring Security 的认证结果。两个请求各自独立认证——同意提交那次不依赖上一次请求留下的会话状态。
 * <p>
 * 授权端点上只认桥接结果：不论请求此前带着什么认证（协议面不读会话，Bearer 也只在 userinfo 端点被读取），
 * 一律换成桥接出的用户；桥接不出用户时请求保持未认证，由授权环节拒绝。
 * </p>
 */
public final class TenantAuthorizationEndpointAuthenticationFilter extends OncePerRequestFilter {

    private static final RequestMatcher AUTHORIZATION_ENDPOINT =
            PathPatternRequestMatcher.withDefaults().matcher("/oauth2/*/authorize");

    private final TenantAuthenticationBridge bridge;

    public TenantAuthorizationEndpointAuthenticationFilter(TenantAuthenticationBridge bridge) {
        this.bridge = bridge;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (AUTHORIZATION_ENDPOINT.matches(request)) {
            TenantRequestContext tenant = TenantRequestContext.require();
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            TenantAuthenticationBridge.TenantSession session = this.bridge.bridge(request, tenant);
            Authentication bridged = session == null ? null : session.authentication();
            if (bridged != null && bridged.isAuthenticated() && !(bridged instanceof AnonymousAuthenticationToken)) {
                context.setAuthentication(portable(bridged));
                // 会话绑定的代次随请求传递：授权码落库时按它们盖章
                tenant.bindSession(session);
            }
            SecurityContextHolder.setContext(context);
        }
        chain.doFilter(request, response);
    }

    /**
     * 把桥接结果换成 {@link UsernamePasswordAuthenticationToken}。认证结果会作为授权记录的属性落库，序列化时
     * 带类型信息、读取时只认白名单里的类型：桥接实现返回什么类型都不该影响授权记录能否读回。
     */
    private static Authentication portable(Authentication bridged) {
        List<SimpleGrantedAuthority> authorities = bridged.getAuthorities().stream()
                .map(granted -> new SimpleGrantedAuthority(granted.getAuthority()))
                .toList();
        return UsernamePasswordAuthenticationToken.authenticated(bridged.getName(), "n/a", authorities);
    }
}
