package cn.ac.fage.accessmesh.common.security;

import java.util.Set;

/**
 * 原生租户令牌会话的不可变认证标记；旧令牌缺少任一标记时拒绝，不猜测租户、代次或凭据代次。
 * <p>
 * 标记写在单个令牌会话里；用户当前的凭据代次另镜像在该用户的账号会话
 * （键 {@link #CREDENTIAL_VERSION}，登录与改密在用户行锁内按数据库当前值写入）。
 * 校验时两者必须相等：令牌签发后发生过改密或密码重置的会话按失效处理。
 * </p>
 */
public record TenantSessionStamp(long epoch, long credentialVersion, boolean forceResetPwd) {
    public static final String EPOCH = "tenantEpoch";
    public static final String CREDENTIAL_VERSION = "credentialVersion";
    public static final String FORCE_RESET = "forceResetPwd";

    /** 强制改密期仅放行的自助认证／改密入口（与平台端 SELF 清单语义对齐） */
    private static final Set<String> SELF_PATHS = Set.of(
        "/api/access/auth/userinfo", "/api/access/auth/user-menu",
        "/api/access/auth/logout", "/api/access/user/reset-password");

    public static TenantSessionStamp from(Object epoch, Object credentialVersion, Object forceReset) {
        long parsedEpoch = positive(epoch);
        long parsedVersion = positive(credentialVersion);
        if (parsedEpoch <= 0 || parsedVersion <= 0 || !(forceReset instanceof Boolean forced)) return null;
        return new TenantSessionStamp(parsedEpoch, parsedVersion, forced);
    }

    /** 账号会话里的当前凭据代次；缺失或非法返回 0（调用方按会话失效处理）。 */
    public static long currentCredentialVersion(Object value) {
        return positive(value);
    }

    /** 门禁代次与凭据代次同时匹配才放行该原生会话。 */
    public boolean admits(TenantGateState gate, long currentCredentialVersion) {
        return gate.permitsSession(epoch) && credentialVersion == currentCredentialVersion;
    }

    public static boolean allowsForcedReset(String path) {
        return SELF_PATHS.contains(path);
    }

    private static long positive(Object value) {
        try {
            long parsed = Long.parseLong(String.valueOf(value));
            return parsed > 0 ? parsed : 0;
        } catch (NumberFormatException exception) {
            return 0;
        }
    }
}
