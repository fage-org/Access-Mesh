package cn.ac.fage.accessmesh.access.auth.oauth2;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.lang.Nullable;
import org.springframework.security.core.Authentication;

/**
 * 授权端点的浏览器会话桥接（契约由 T-ACCESS-183 定义，真实实现随 T-ACCESS-184 接入）。
 * <p>
 * 授权码流程要求请求已携带终端用户的认证结果。租户浏览器会话由 Sa-Token 的 HttpOnly Cookie 承载，
 * 桥接实现把它换成 Spring Security 的 {@link Authentication}；没有桥接实现时授权端点对所有人都是未认证。
 * </p>
 * <p>
 * 约定：{@link TenantSession#authentication()} 的 {@link Authentication#getName()} 是用户的十进制 ID——它成为授权记录的
 * {@code principal_name} 与令牌的 {@code sub}，并要求能被授权记录的属性序列化按类型信息还原（例如
 * {@code UsernamePasswordAuthenticationToken} 配 {@code SimpleGrantedAuthority}）。
 * </p>
 */
@FunctionalInterface
public interface TenantAuthenticationBridge {

    /**
     * 按当前请求解析租户浏览器会话对应的已认证用户。
     *
     * @return 会话；未登录、会话失效或不属于路径上的租户时返回 null
     */
    @Nullable
    TenantSession bridge(HttpServletRequest request, TenantRequestContext tenant);

    /**
     * 桥接出的会话：用户的认证结果，以及会话建立时绑定在会话上的租户会话代次与凭据代次。
     * <p>
     * 授权码按这两个会话值盖章，不取数据库的当前值。桥接校验通过之后、授权码落库之前，用户可能恰好改了密码、
     * 租户可能恰好重置了会话代次：这时数据库里已经是新值，旧会话却已被吊销。按会话值盖章，旧会话签出的授权码
     * 在兑换与刷新时必然因代次对不上被拒；按数据库当前值盖章则会被当作新会话的授权接受。会话值与数据库当前值
     * 是否一致由桥接实现负责比对。
     * </p>
     */
    record TenantSession(Authentication authentication, long sessionEpoch, long credentialVersion) {}
}
