package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.support.lob.DefaultLobHandler;
import org.springframework.lang.Nullable;
import org.springframework.security.jackson.SecurityJacksonModules;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 授权记录的持久化入口（PostgreSQL，T-ACCESS-183）：包在框架的 JDBC 实现外面，补上本服务的事实盖章、行锁与令牌撤销。
 * <p>
 * <b>盖章</b>：授权码签发时把委托链事实（租户、用户、会话绑定的租户会话代次与凭据代次、链的起止时间）写进授权记录的属性；
 * client_credentials 写入服务主体事实。之后兑换与刷新都拿这组事实和当前状态比对。
 * </p>
 * <p>
 * <b>行锁</b>：框架的 JDBC 实现对并发没有任何控制——同一枚授权码的两个并发兑换、同一枚刷新令牌的两个并发
 * 刷新，各自读到未消费的记录后都会签出令牌。这里提供 {@link #lockByToken}：调用方在事务里先对持有该凭据的
 * 授权记录 {@code SELECT ... FOR UPDATE}，再执行框架的兑换/刷新逻辑，后到的事务等前一个提交后读到的就是
 * 已消费的状态，被框架按已使用拒绝。框架保存授权记录是整行回写，撤销这类先读后写的操作同样要先锁行，
 * 否则会把并发刷新刚写入的新令牌覆盖回旧值。
 * </p>
 * <p>
 * <b>连接</b>：传入的 {@code JdbcOperations} 必须挂在 MyBatis 的数据源上，与领域层的 MyBatis 读取在同一事务里
 * 共用连接，行锁才护得住后续读写。
 * </p>
 * <p>
 * 授权记录所属的客户端停用、删除或不属于当前租户时，读取一律视为不存在：框架的行映射器遇到查不到的客户端
 * 会抛数据读取失败，这里转成 null，令牌端点据此回 {@code invalid_grant} 而不是服务器错误。
 * </p>
 */
public final class TenantOAuth2AuthorizationService implements OAuth2AuthorizationService {

    static final String LOCK_BY_CODE_SQL =
            "SELECT id FROM oauth2_authorization WHERE authorization_code_value = ? FOR UPDATE";

    static final String LOCK_BY_REFRESH_TOKEN_SQL =
            "SELECT id FROM oauth2_authorization WHERE refresh_token_value = ? FOR UPDATE";

    /** 不限令牌类型时按四种凭据列定位：撤销端点收到的令牌可以是其中任意一种（含 ID 令牌）。 */
    static final String LOCK_BY_ANY_TOKEN_SQL =
            "SELECT id FROM oauth2_authorization WHERE authorization_code_value = ? OR access_token_value = ?"
                    + " OR refresh_token_value = ? OR oidc_id_token_value = ? FOR UPDATE";

    /** 同意提交按 state 定位那条等待同意的授权记录。 */
    static final String LOCK_BY_STATE_SQL = "SELECT id FROM oauth2_authorization WHERE state = ? FOR UPDATE";

    private static final String JTI_CLAIM = "jti";

    private final JdbcOperations jdbcOperations;

    /** 注册客户端的读取入口：框架的 JDBC 实现按 {@link RegisteredClientRepository} 使用，这里另按行读取客户端配置。 */
    private final TenantRegisteredClientRepository clients;

    private final UserDomainService users;

    private final OAuth2TokenBlacklist blacklist;

    /** 框架的 JDBC 实现，首次使用时构建。 */
    private volatile OAuth2AuthorizationService delegate;

    public TenantOAuth2AuthorizationService(JdbcOperations jdbcOperations,
                                            TenantRegisteredClientRepository clients, UserDomainService users,
                                            OAuth2TokenBlacklist blacklist) {
        this.jdbcOperations = jdbcOperations;
        this.clients = clients;
        this.users = users;
        this.blacklist = blacklist;
    }

    /**
     * 框架实现在构造时读取列的数据库元数据并据此决定参数绑定方式；连空库启动时迁移尚未建表，
     * 此时构造会读不到元数据而退回错误的默认类型，所以推迟到首次使用（启动迁移之后）再构建。
     */
    private OAuth2AuthorizationService delegate() {
        OAuth2AuthorizationService service = this.delegate;
        if (service == null) {
            synchronized (this) {
                service = this.delegate;
                if (service == null) {
                    service = newJdbcService();
                    this.delegate = service;
                }
            }
        }
        return service;
    }

    private JdbcOAuth2AuthorizationService newJdbcService() {
        JdbcOAuth2AuthorizationService service =
                new JdbcOAuth2AuthorizationService(this.jdbcOperations, this.clients);
        JsonMapper json = authorizationJson();
        JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationRowMapper rowMapper =
                new JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationRowMapper(this.clients, json);
        rowMapper.setLobHandler(new DefaultLobHandler());
        service.setAuthorizationRowMapper(rowMapper);
        service.setAuthorizationParametersMapper(
                new JdbcOAuth2AuthorizationService.JsonMapperOAuth2AuthorizationParametersMapper(json));
        return service;
    }

    /**
     * 授权记录的 JSON 编解码：沿用框架的安全模块（多态类型只认白名单，防反序列化攻击），另放行 JDK 的装箱数值。
     * <p>
     * 访问令牌的声明随授权记录落库，数值声明带类型标记写入；框架的默认白名单里没有这些类型，写进去的记录
     * 会读不回来——之后这枚凭据的兑换、刷新、自省与撤销全部失败。
     * </p>
     */
    static JsonMapper authorizationJson() {
        BasicPolymorphicTypeValidator.Builder validator = BasicPolymorphicTypeValidator.builder()
                .allowIfSubType(Long.class);
        return JsonMapper.builder()
                .addModules(SecurityJacksonModules.getModules(TenantOAuth2AuthorizationService.class.getClassLoader(),
                        validator))
                .build();
    }

    @Override
    public void save(OAuth2Authorization authorization) {
        delegate().save(stamp(authorization));
    }

    @Override
    public void remove(OAuth2Authorization authorization) {
        delegate().remove(authorization);
    }

    @Override
    @Nullable
    public OAuth2Authorization findById(String id) {
        return lookup(() -> delegate().findById(id));
    }

    @Override
    @Nullable
    public OAuth2Authorization findByToken(String token, @Nullable OAuth2TokenType tokenType) {
        return lookup(() -> delegate().findByToken(token, tokenType));
    }

    /**
     * 必须在调用方开启的事务内执行：对持有该凭据值的授权记录加行锁并返回它；没有这样的记录返回 null。
     * {@code tokenType} 为 {@link OAuth2TokenType#REFRESH_TOKEN} 时按刷新令牌值定位，为 {@code state} 时定位等待同意的
     * 授权请求，为 null 时不限类型，其余按授权码值定位。
     */
    @Nullable
    public OAuth2Authorization lockByToken(String tokenValue, @Nullable OAuth2TokenType tokenType) {
        String sql;
        Object[] arguments;
        if (tokenType == null) {
            sql = LOCK_BY_ANY_TOKEN_SQL;
            arguments = new Object[] { tokenValue, tokenValue, tokenValue, tokenValue };
        }
        else if (OAuth2ParameterNames.STATE.equals(tokenType.getValue())) {
            sql = LOCK_BY_STATE_SQL;
            arguments = new Object[] { tokenValue };
        }
        else {
            sql = OAuth2TokenType.REFRESH_TOKEN.equals(tokenType) ? LOCK_BY_REFRESH_TOKEN_SQL : LOCK_BY_CODE_SQL;
            arguments = new Object[] { tokenValue };
        }
        List<String> ids = jdbcOperations.queryForList(sql, String.class, arguments);
        if (ids.isEmpty()) {
            return null;
        }
        OAuth2Authorization authorization = lookup(() -> delegate().findById(ids.get(0)));
        // 等锁期间前一个事务可能已经换掉了刷新令牌、或用掉了 state：读到的记录不再持有这枚凭据时按不存在处理
        return authorization != null && held(authorization, tokenValue, tokenType) ? authorization : null;
    }

    private static boolean held(OAuth2Authorization authorization, String tokenValue, @Nullable OAuth2TokenType tokenType) {
        return tokenType != null && OAuth2ParameterNames.STATE.equals(tokenType.getValue())
                ? tokenValue.equals(authorization.getAttribute(OAuth2ParameterNames.STATE))
                : authorization.getToken(tokenValue) != null;
    }

    /**
     * 撤销授权记录上的 {@code tokenValue}：记录里标记失效。被撤销的是访问令牌或刷新令牌时，当前访问令牌另写
     * 撤销黑名单——访问令牌是自包含的 JWT，资源方离线验签看不到记录里的失效标记；按 RFC 6749 §6，撤销刷新
     * 令牌时基于同一授权签出的访问令牌一并失效。调用方负责先对这条记录加行锁。
     */
    public void revoke(OAuth2Authorization authorization, String tokenValue) {
        OAuth2Authorization.Token<OAuth2Token> presented = authorization.getToken(tokenValue);
        if (presented == null) {
            return;
        }
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
        boolean accessTokenRevoked = (refreshToken != null && tokenValue.equals(refreshToken.getToken().getTokenValue()))
                || (accessToken != null && tokenValue.equals(accessToken.getToken().getTokenValue()));
        save(OAuth2Authorization.from(authorization).invalidate(presented.getToken()).build());
        if (accessToken != null && accessTokenRevoked) {
            blacklistAccessToken(accessToken);
        }
    }

    /**
     * 作废这条授权签出的全部令牌（授权码、访问令牌与刷新令牌）：授权码被重复兑换、或被别的客户端拿去兑换时调用。
     * 调用方负责先加行锁。
     */
    public void revokeGrant(OAuth2Authorization authorization) {
        OAuth2Authorization.Builder revoked = OAuth2Authorization.from(authorization);
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = authorization.getAccessToken();
        OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
        if (code != null) {
            // 授权码被别的客户端拿去兑换时还没有兑换过：不标记失效，原客户端拿着它仍能兑换
            revoked.invalidate(code.getToken());
        }
        if (refreshToken != null) {
            // 框架语义：刷新令牌失效时访问令牌一并失效
            revoked.invalidate(refreshToken.getToken());
        }
        else if (accessToken != null) {
            revoked.invalidate(accessToken.getToken());
        }
        save(revoked.build());
        if (accessToken != null) {
            blacklistAccessToken(accessToken);
        }
    }

    /**
     * 刷新轮换之后作废被换下的访问令牌。轮换后旧访问令牌已不在授权记录里，自省与 userinfo 据此按失效处理；
     * 离线验签的资源方看不到授权记录，只能靠黑名单——不写的话，同一枚令牌在授权服务器这里是失效的、
     * 在资源方那里却还能用到到期。
     */
    void supersedeAccessToken(OAuth2Authorization beforeRefresh) {
        OAuth2Authorization.Token<OAuth2AccessToken> accessToken = beforeRefresh.getAccessToken();
        if (accessToken != null && !accessToken.isInvalidated()) {
            blacklistAccessToken(accessToken);
        }
    }

    /** 授权记录里访问令牌的 {@code jti} 写进撤销黑名单，键随令牌剩余有效期过期。 */
    private void blacklistAccessToken(OAuth2Authorization.Token<OAuth2AccessToken> accessToken) {
        Map<String, Object> claims = accessToken.getClaims();
        if (claims != null && claims.get(JTI_CLAIM) instanceof String identifier) {
            blacklist.revoke(identifier, accessToken.getToken().getExpiresAt());
        }
    }

    private interface Lookup {
        OAuth2Authorization get();
    }

    /** 授权记录所属的客户端在当前租户下查不到时，行映射器抛数据读取失败：按记录不存在处理。 */
    @Nullable
    private static OAuth2Authorization lookup(Lookup lookup) {
        try {
            return lookup.get();
        }
        catch (DataRetrievalFailureException clientUnavailable) {
            return null;
        }
    }

    /** 没有事实的授权记录在首次保存时盖章；已有事实的（兑换、刷新、撤销）原样保存。 */
    private OAuth2Authorization stamp(OAuth2Authorization authorization) {
        if (AuthorizationFacts.from(authorization) != null) {
            return authorization;
        }
        TenantRequestContext tenant = TenantRequestContext.current();
        if (tenant == null) {
            return authorization;
        }
        AuthorizationGrantType grant = authorization.getAuthorizationGrantType();
        AuthorizationFacts facts;
        if (AuthorizationGrantType.AUTHORIZATION_CODE.equals(grant)) {
            facts = delegationChainFacts(tenant, authorization);
        }
        else if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(grant)) {
            facts = AuthorizationFacts.service(tenant.tenantId(), tenant.sessionEpoch());
        }
        else {
            facts = null;
        }
        return facts == null ? authorization : facts.stamp(authorization);
    }

    /**
     * 授权码签发时的委托链事实。链从首次授权起算，期限取当时客户端的 refreshTokenTtl（客户端不允许刷新时取
     * accessTokenTtl），之后刷新不延长。租户会话代次与凭据代次取桥接出的会话上绑定的值，不取数据库当前值：
     * 桥接校验通过之后、这里落库之前有人改了密码或重置了租户代次，旧会话签出的授权码兑换时必然被拒；取数据库
     * 当前值则会把已被吊销的会话当成新会话接受。读不到用户、用户已不活跃、没有桥接出的会话时不盖章，兑换时按缺少事实拒绝。
     */
    @Nullable
    private AuthorizationFacts delegationChainFacts(TenantRequestContext tenant, OAuth2Authorization authorization) {
        OAuth2Authorization.Token<OAuth2AuthorizationCode> code = authorization.getToken(OAuth2AuthorizationCode.class);
        long userId = parseId(authorization.getPrincipalName());
        long clientId = parseId(authorization.getRegisteredClientId());
        TenantAuthenticationBridge.TenantSession session = tenant.session();
        if (code == null || userId < 0 || clientId < 0 || session == null) {
            return null;
        }
        SysOauth2Client client = clients.clientRow(tenant, clientId);
        SysUser user = tenant.memo("user:" + userId, () -> users.selectValidById(tenant.tenantId(), userId));
        if (client == null || user == null || !users.isActive(user)) {
            return null;
        }
        boolean refreshable = OAuth2GrantTypes.parse(client.getGrantTypes()).contains(OAuth2GrantTypes.REFRESH_TOKEN);
        Duration chain = Duration.ofSeconds(refreshable ? client.getRefreshTokenTtl() : client.getAccessTokenTtl());
        Instant issuedAt = code.getToken().getIssuedAt() != null ? code.getToken().getIssuedAt() : Instant.now();
        return AuthorizationFacts.user(tenant.tenantId(), userId, session.sessionEpoch(), session.credentialVersion(),
                issuedAt, issuedAt.plus(chain));
    }

    private static long parseId(String value) {
        if (value == null) {
            return -1;
        }
        try {
            return Long.parseLong(value);
        }
        catch (NumberFormatException notAnId) {
            return -1;
        }
    }
}
