package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.lang.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 当前协议请求的租户事实：由 {@link TenantPathContextFilter} 从请求路径的 {@code {tenantCode}} 解析并绑定，
 * 授权服务器各组件（客户端查找、令牌声明、状态校验）在同一个请求线程上读取。
 * <p>
 * 请求内的只读查询可经 {@link #memo} 合并：同一次请求里 Spring Authorization Server 会多次按标识取同一个
 * 客户端，或先校验再签发同一用户，命中后不再查库。
 * </p>
 */
public final class TenantRequestContext {

    private static final ThreadLocal<TenantRequestContext> CURRENT = new ThreadLocal<>();

    private final long tenantId;
    private final String tenantCode;
    private final String issuer;
    private final long sessionEpoch;
    private final Map<String, Object> memo = new HashMap<>();
    /** 授权端点上桥接出的会话（含登录时绑定的代次）；由认证桥接过滤器登记。 */
    @Nullable
    private TenantAuthenticationBridge.TenantSession session;

    TenantRequestContext(long tenantId, String tenantCode, String issuer, long sessionEpoch) {
        this.tenantId = tenantId;
        this.tenantCode = tenantCode;
        this.issuer = issuer;
        this.sessionEpoch = sessionEpoch;
    }

    static void bind(TenantRequestContext context) {
        CURRENT.set(context);
    }

    static void clear() {
        CURRENT.remove();
    }

    /** 登记授权端点桥接出的会话；由认证桥接过滤器在放行请求之前调用。 */
    void bindSession(TenantAuthenticationBridge.TenantSession session) {
        this.session = session;
    }

    /** 本次请求在授权端点上桥接出的会话；其它端点或未登录时为 null。 */
    @Nullable
    public TenantAuthenticationBridge.TenantSession session() {
        return session;
    }

    /** 当前请求的租户事实；不在协议请求内（或未通过租户路径解析）时为 null。 */
    @Nullable
    public static TenantRequestContext current() {
        return CURRENT.get();
    }

    /** 当前请求的租户事实；不在协议请求内时抛 {@link IllegalStateException}（接线缺陷，不是外部输入）。 */
    public static TenantRequestContext require() {
        TenantRequestContext context = CURRENT.get();
        if (context == null) {
            throw new IllegalStateException("协议请求缺少租户上下文：请求未经过租户路径解析过滤器");
        }
        return context;
    }

    public long tenantId() {
        return tenantId;
    }

    public String tenantCode() {
        return tenantCode;
    }

    public String issuer() {
        return issuer;
    }

    /** 解析请求时租户的会话代次（{@code sys_tenant.session_epoch}）；用户委托链盖章用的是会话绑定的值，见 {@link #session()}。 */
    public long sessionEpoch() {
        return sessionEpoch;
    }

    /** 请求内缓存：同一键只加载一次，加载结果为 null 时不缓存。 */
    @SuppressWarnings("unchecked")
    public <T> T memo(String key, Supplier<T> loader) {
        if (memo.containsKey(key)) {
            return (T) memo.get(key);
        }
        T value = loader.get();
        if (value != null) {
            memo.put(key, value);
        }
        return value;
    }

    /** 登记一次已经读到的值，后续同键的 {@link #memo} 不再查库。 */
    public <T> void remember(String key, T value) {
        if (value != null) {
            memo.put(key, value);
        }
    }

    @Override
    public String toString() {
        return "TenantRequestContext[tenantId=" + tenantId + ", tenantCode=" + tenantCode + ", issuer=" + issuer + "]";
    }
}
