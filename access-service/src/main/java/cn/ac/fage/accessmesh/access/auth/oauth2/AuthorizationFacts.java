package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/**
 * 一条授权记录（或由它签出的访问令牌）绑定的租户、主体与委托链事实（T-ACCESS-183）。
 * <p>
 * 授权码签发时把事实写入授权记录的属性并随记录持久化；之后每次兑换与刷新都拿它和当前状态比对
 * （见 {@link OAuth2AuthorizationStateValidator}），访问令牌里也带同一组声明，供资源方做同样的核对。
 * 属性值一律存字符串：框架的属性序列化对 JSON 数字不保留长整型，按 Long 读取会得到 Integer。
 * </p>
 *
 * @param tenantId          租户
 * @param subjectType       主体类型：{@code USER}（终端用户委托）或 {@code SERVICE}（client_credentials）
 * @param userId            用户 ID；主体为 SERVICE 时为 null
 * @param sessionEpoch      签发时租户的会话代次（{@code sys_tenant.session_epoch}）
 * @param credentialVersion 签发时用户的凭据代次（{@code sys_user.credential_version}）；主体为 SERVICE 时为 0
 * @param chainIssuedAt     委托链起算时间（首次授权的时刻）；主体为 SERVICE 时为 null
 * @param chainExpiresAt    委托链绝对到期时间，刷新不延长；主体为 SERVICE 时为 null
 */
public record AuthorizationFacts(long tenantId, String subjectType, Long userId, long sessionEpoch,
                                 long credentialVersion, Instant chainIssuedAt, Instant chainExpiresAt) {

    /** 访问令牌声明名。 */
    public static final String TENANT_CLAIM = "tid";

    public static final String SESSION_EPOCH_CLAIM = "se";

    public static final String CREDENTIAL_VERSION_CLAIM = "cv";

    public static final String SUBJECT_TYPE_CLAIM = "subject_type";

    public static final String CLIENT_ID_CLAIM = "client_id";

    public static final String CHAIN_ISSUED_AT_CLAIM = "chain_iat";

    public static final String CHAIN_EXPIRES_AT_CLAIM = "chain_exp";

    /** 主体类型取值。 */
    public static final String SUBJECT_USER = "USER";

    public static final String SUBJECT_SERVICE = "SERVICE";

    /** 授权记录属性名前缀；与框架自己的属性区分。 */
    static final String ATTRIBUTE_PREFIX = "accessmesh.";

    static final String TENANT_ATTRIBUTE = ATTRIBUTE_PREFIX + "tenant_id";

    static final String SUBJECT_TYPE_ATTRIBUTE = ATTRIBUTE_PREFIX + "subject_type";

    static final String USER_ID_ATTRIBUTE = ATTRIBUTE_PREFIX + "user_id";

    static final String SESSION_EPOCH_ATTRIBUTE = ATTRIBUTE_PREFIX + "session_epoch";

    static final String CREDENTIAL_VERSION_ATTRIBUTE = ATTRIBUTE_PREFIX + "credential_version";

    static final String CHAIN_ISSUED_AT_ATTRIBUTE = ATTRIBUTE_PREFIX + "chain_iat";

    static final String CHAIN_EXPIRES_AT_ATTRIBUTE = ATTRIBUTE_PREFIX + "chain_exp";

    private static final String USER = SUBJECT_USER;

    private static final String SERVICE = SUBJECT_SERVICE;

    public AuthorizationFacts {
        boolean user = USER.equals(subjectType);
        boolean service = SERVICE.equals(subjectType);
        if (!user && !service) {
            throw new IllegalArgumentException("subject_type must be USER or SERVICE");
        }
        if ((user && userId == null) || (!user && userId != null)) {
            throw new IllegalArgumentException("user_id is required for USER and must be absent for SERVICE");
        }
        if (chainIssuedAt == null ^ chainExpiresAt == null
                || (chainExpiresAt != null && chainExpiresAt.isBefore(chainIssuedAt))) {
            throw new IllegalArgumentException("chain bounds must be both absent or a non-empty interval");
        }
    }

    /** 终端用户委托链的事实。 */
    public static AuthorizationFacts user(long tenantId, long userId, long sessionEpoch, long credentialVersion,
                                          Instant chainIssuedAt, Instant chainExpiresAt) {
        return new AuthorizationFacts(tenantId, USER, userId, sessionEpoch, credentialVersion, chainIssuedAt,
                chainExpiresAt);
    }

    /** client_credentials 的事实：没有用户与委托链。 */
    public static AuthorizationFacts service(long tenantId, long sessionEpoch) {
        return new AuthorizationFacts(tenantId, SERVICE, null, sessionEpoch, 0L, null, null);
    }

    /** 授权记录里的委托链绝对到期时间（Unix 秒），没有委托链时为 null。 */
    public Long chainExpiresAtEpochSeconds() {
        return chainExpiresAt == null ? null : chainExpiresAt.getEpochSecond();
    }

    /** 委托链在 {@code now} 是否已经到期（到期时刻本身算到期）；没有委托链时为 false。 */
    public boolean chainExpired(Instant now) {
        return chainExpiresAt != null && !now.isBefore(chainExpiresAt);
    }

    /**
     * 从授权记录属性读出事实；记录没有盖章时返回 null。属性残缺或不成合法区间（例如链的起止被改动得倒了过来）
     * 同样返回 null：调用方按「没有事实」拒绝，不抛服务器错误。
     */
    static AuthorizationFacts from(OAuth2Authorization authorization) {
        Map<String, Object> attributes = authorization.getAttributes();
        if (!(attributes.get(TENANT_ATTRIBUTE) instanceof String tenantId)) {
            return null;
        }
        try {
            String subjectType = (String) attributes.get(SUBJECT_TYPE_ATTRIBUTE);
            String userId = (String) attributes.get(USER_ID_ATTRIBUTE);
            String chainIssuedAt = (String) attributes.get(CHAIN_ISSUED_AT_ATTRIBUTE);
            String chainExpiresAt = (String) attributes.get(CHAIN_EXPIRES_AT_ATTRIBUTE);
            return new AuthorizationFacts(Long.parseLong(tenantId), subjectType,
                    userId == null ? null : Long.valueOf(userId),
                    Long.parseLong((String) attributes.get(SESSION_EPOCH_ATTRIBUTE)),
                    Long.parseLong((String) attributes.get(CREDENTIAL_VERSION_ATTRIBUTE)),
                    chainIssuedAt == null ? null : Instant.ofEpochSecond(Long.parseLong(chainIssuedAt)),
                    chainExpiresAt == null ? null : Instant.ofEpochSecond(Long.parseLong(chainExpiresAt)));
        }
        catch (RuntimeException malformed) {
            return null;
        }
    }

    /** 返回带事实属性的副本；已有事实的原样返回。 */
    OAuth2Authorization stamp(OAuth2Authorization authorization) {
        return OAuth2Authorization.from(authorization).attributes(attributes -> {
            attributes.put(TENANT_ATTRIBUTE, String.valueOf(tenantId));
            attributes.put(SUBJECT_TYPE_ATTRIBUTE, subjectType);
            attributes.put(SESSION_EPOCH_ATTRIBUTE, String.valueOf(sessionEpoch));
            attributes.put(CREDENTIAL_VERSION_ATTRIBUTE, String.valueOf(credentialVersion));
            if (userId != null) {
                attributes.put(USER_ID_ATTRIBUTE, String.valueOf(userId));
            }
            if (chainIssuedAt != null) {
                attributes.put(CHAIN_ISSUED_AT_ATTRIBUTE, String.valueOf(chainIssuedAt.getEpochSecond()));
                attributes.put(CHAIN_EXPIRES_AT_ATTRIBUTE, String.valueOf(chainExpiresAt.getEpochSecond()));
            }
        }).build();
    }

    /** 访问令牌里的事实；令牌缺声明时抛 {@link IllegalArgumentException}。 */
    static AuthorizationFacts fromClaims(Jwt jwt) {
        String subjectType = jwt.getClaimAsString(SUBJECT_TYPE_CLAIM);
        boolean user = USER.equals(subjectType);
        Long userId = user ? Long.valueOf(Objects.requireNonNull(jwt.getSubject(), "sub")) : null;
        Long chainIssuedAt = number(jwt, CHAIN_ISSUED_AT_CLAIM);
        Long chainExpiresAt = number(jwt, CHAIN_EXPIRES_AT_CLAIM);
        return new AuthorizationFacts(Objects.requireNonNull(number(jwt, TENANT_CLAIM), "tid"),
                subjectType, userId, Objects.requireNonNull(number(jwt, SESSION_EPOCH_CLAIM), "se"),
                Objects.requireNonNull(number(jwt, CREDENTIAL_VERSION_CLAIM), "cv"),
                chainIssuedAt == null ? null : Instant.ofEpochSecond(chainIssuedAt),
                chainExpiresAt == null ? null : Instant.ofEpochSecond(chainExpiresAt));
    }

    private static Long number(Jwt jwt, String claim) {
        Object value = jwt.getClaims().get(claim);
        if (value == null) {
            return null;
        }
        return value instanceof Number parsed ? parsed.longValue() : Long.valueOf(value.toString());
    }
}
