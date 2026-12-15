package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessDeniedException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.user.entity.SysUser;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.springframework.dao.DataAccessException;
import org.springframework.lang.Nullable;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;

/**
 * 授权事实与当前状态的核对（T-ACCESS-183）：兑换授权码、刷新令牌、自省与 userinfo 都走这里。
 * <p>
 * 核对项：租户仍启用且会话代次未变（{@code se}）；用户仍属于该租户、启用、未处于强制改密且凭据代次未变
 * （{@code cv}）；委托链未过绝对期限；访问令牌另核对未进撤销黑名单、签发它的客户端仍启用。
 * 门禁或黑名单无法建立可信状态时抛出异常，由调用方按无法判定拒绝。
 * </p>
 */
public final class OAuth2AuthorizationStateValidator {

    private final TenantAccessGuard accessGuard;

    private final UserDomainService users;

    private final TenantRegisteredClientRepository clients;

    private final OAuth2TokenBlacklist blacklist;

    public OAuth2AuthorizationStateValidator(TenantAccessGuard accessGuard, UserDomainService users,
                                             TenantRegisteredClientRepository clients, OAuth2TokenBlacklist blacklist) {
        this.accessGuard = accessGuard;
        this.users = users;
        this.clients = clients;
        this.blacklist = blacklist;
    }

    /** 授权记录的事实是否仍然成立；成立返回 null，否则返回可入日志的固定原因。 */
    @Nullable
    public String verify(AuthorizationFacts facts) {
        try {
            accessGuard.requireEpoch(facts.tenantId(), facts.sessionEpoch());
        }
        catch (TenantAccessDeniedException rejected) {
            return "tenant gate rejected";
        }
        if (AuthorizationFacts.SUBJECT_USER.equals(facts.subjectType())) {
            SysUser user = users.selectValidById(facts.tenantId(), facts.userId());
            if (user == null || !users.isActive(user)) {
                return "user inactive";
            }
            if (!Long.valueOf(facts.credentialVersion()).equals(user.getCredentialVersion())) {
                return "credential changed";
            }
        }
        return null;
    }

    /** 委托链是否已过绝对期限。 */
    public boolean chainExpired(AuthorizationFacts facts, Instant now) {
        return facts.chainExpiresAt() != null && !now.isBefore(facts.chainExpiresAt());
    }

    /**
     * 已验签访问令牌在当前租户下是否仍然有效（验签与有效期由 JwtDecoder 负责，这里只核对状态）。
     * 有效返回 null，否则返回可入日志的固定原因。
     */
    @Nullable
    public String verifyAccessToken(Jwt jwt, TenantRequestContext tenant) {
        if (isRevoked(jwt.getId())) {
            return "access token revoked";
        }
        AuthorizationFacts facts;
        try {
            facts = AuthorizationFacts.fromClaims(jwt);
        }
        catch (RuntimeException malformed) {
            return "access token without tenant claims";
        }
        if (facts.tenantId() != tenant.tenantId()) {
            return "tenant mismatch";
        }
        if (chainExpired(facts, Instant.now())) {
            return "chain expired";
        }
        String clientId = jwt.getClaimAsString(AuthorizationFacts.CLIENT_ID_CLAIM);
        if (clientId == null || clients.findByClientId(clientId) == null) {
            return "client inactive";
        }
        return verify(facts);
    }

    /** 黑名单读不到可信结果（Redis 故障）时抛 {@link OAuth2StateUnavailableException}，不得按未撤销处理。 */
    private boolean isRevoked(String jti) {
        try {
            return blacklist.isRevoked(jti);
        }
        catch (DataAccessException redisUnavailable) {
            throw new OAuth2StateUnavailableException(redisUnavailable);
        }
    }
}
