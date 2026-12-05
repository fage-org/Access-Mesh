package cn.ac.fage.accessmesh.access.auth.security;

import cn.ac.fage.accessmesh.access.infrastructure.util.HttpRequestUtils;

/**
 * 认证失败安全日志的公共口径（T-ACCESS-164）。
 * <p>
 * 租户侧登录日志表 {@code sys_login_log} 已随租户旧审计移除：租户登录失败与 OAuth2 令牌
 * 兑换/刷新失败改为各输出一条 WARN 结构化日志，成功登录不输出。可被请求方操控的字段
 * （用户名、clientId、User-Agent，以及含登记值的原因文本）先经 {@link #safe} 压成单行并截断，
 * 防止日志注入与超长日志行；日志不记录密码、验证码、授权码或令牌。
 * </p>
 */
public final class AuthFailureLog {

    /** 用户名 / clientId 入日志的长度上限。 */
    public static final int IDENTIFIER_MAX_LEN = 128;

    /** User-Agent 入日志的长度上限。 */
    public static final int USER_AGENT_MAX_LEN = 512;

    /** 失败原因入日志的长度上限：原因由固定文案与至多一个 clientId 组成，此上限只防超长日志行。 */
    public static final int REASON_MAX_LEN = 256;

    private AuthFailureLog() {
    }

    /**
     * 压成单行并截断：控制字符（含换行、制表）替换为空格；null 原样返回。
     */
    public static String safe(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String singleLine = value.replaceAll("\\p{Cntrl}", " ");
        return singleLine.length() <= maxLength ? singleLine : singleLine.substring(0, maxLength);
    }

    /** 当前请求的客户端 IP（经网关时为网关重建的单值 X-Forwarded-For 首段）；无请求上下文时为 null。 */
    public static String clientIp() {
        return HttpRequestUtils.getClientIp(HttpRequestUtils.currentRequest());
    }

    /** 当前请求的 User-Agent（单行、限长）；无请求上下文时为 null。 */
    public static String userAgent() {
        return safe(HttpRequestUtils.getUserAgent(HttpRequestUtils.currentRequest()), USER_AGENT_MAX_LEN);
    }
}
