package cn.ac.fage.accessmesh.access.auth.oauth2;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 标准 OAuth2 协议层支持的授权类型与客户端类型（T-ACCESS-183），以及客户端管理入口的写入校验。
 * <p>
 * 协议层只认 {@code authorization_code}、{@code client_credentials}、{@code refresh_token} 三种；
 * {@code password} 模式已淘汰，管理入口拒绝写入，存量行里的该取值在协议层被忽略。
 * </p>
 */
public final class OAuth2GrantTypes {

    public static final String AUTHORIZATION_CODE = "authorization_code";

    public static final String CLIENT_CREDENTIALS = "client_credentials";

    public static final String REFRESH_TOKEN = "refresh_token";

    /** 已淘汰的授权模式。 */
    public static final String RETIRED_PASSWORD = "password";

    public static final String CONFIDENTIAL = "CONFIDENTIAL";

    public static final String PUBLIC = "PUBLIC";

    private static final Set<String> SUPPORTED = Set.of(AUTHORIZATION_CODE, CLIENT_CREDENTIALS, REFRESH_TOKEN);

    private OAuth2GrantTypes() {
    }

    /** 拆分逗号分隔的授权类型：去空白、去空项、保持顺序、丢弃重复项；不判断是否受支持。 */
    public static List<String> parse(String grantTypes) {
        Set<String> parsed = new LinkedHashSet<>();
        if (grantTypes != null) {
            for (String item : grantTypes.split(",")) {
                if (!item.isBlank()) {
                    parsed.add(item.strip());
                }
            }
        }
        return new ArrayList<>(parsed);
    }

    /** 是否为协议层支持的授权类型。 */
    public static boolean isSupported(String grantType) {
        return SUPPORTED.contains(grantType);
    }

    /**
     * 客户端创建与更新时的授权类型校验；{@code grantTypes} 传更新后的最终取值。不合法时抛
     * {@link IllegalArgumentException}，消息可直接作为参数错误文案。
     * <ul>
     *   <li>至少一项，且每一项都必须是协议层支持的三种之一（{@code password} 已淘汰）；</li>
     *   <li>{@code client_credentials} 只允许机密客户端：公开客户端没有密钥，令牌端点上无法证明身份，
     *       登记了也换不到令牌。</li>
     * </ul>
     * 回调地址不在这里校验：{@code authorization_code} 客户端没登记回调地址时，授权端点会以协议错误拒绝
     * （契约 §2.7「新 authorize 无合法回调而拒绝」），不影响既有令牌。
     */
    public static void validate(String clientType, String grantTypes) {
        List<String> parsed = parse(grantTypes);
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException("grantTypes 不能为空");
        }
        for (String grantType : parsed) {
            if (RETIRED_PASSWORD.equals(grantType)) {
                throw new IllegalArgumentException("password 授权模式已淘汰，不能授予客户端");
            }
            if (!isSupported(grantType)) {
                throw new IllegalArgumentException("不支持的授权类型: " + grantType);
            }
        }
        if (parsed.contains(CLIENT_CREDENTIALS) && !CONFIDENTIAL.equals(clientType)) {
            throw new IllegalArgumentException("client_credentials 仅机密客户端可用");
        }
    }
}
