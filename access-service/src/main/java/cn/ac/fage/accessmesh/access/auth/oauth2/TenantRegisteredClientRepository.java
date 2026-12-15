package cn.ac.fage.accessmesh.access.auth.oauth2;

import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 把 {@code sys_oauth2_client} 映射成框架的客户端模型，并按当前请求的租户解析（T-ACCESS-183）。
 * <p>
 * 框架按 {@code (tenant_id, client_id)} 之外的形态调用本仓库：{@code findByClientId} 只有 client_id，
 * 租户取自当前请求路径解析出的 {@link TenantRequestContext}；{@code findById} 的入参是客户端行的主键
 * （主键全局唯一），取到行后再核对它属于当前请求的租户——跨租户的授权码与令牌因此不能借道别的租户路径使用。
 * 只返回启用且未删除的客户端：客户端停用后，它在协议层等同于不存在。
 * </p>
 */
public final class TenantRegisteredClientRepository implements RegisteredClientRepository {

    private final OAuth2ClientDomainService clients;

    public TenantRegisteredClientRepository(OAuth2ClientDomainService clients) {
        this.clients = clients;
    }

    @Override
    public RegisteredClient findById(String id) {
        TenantRequestContext tenant = TenantRequestContext.current();
        long rowId = parseId(id);
        if (tenant == null || rowId < 0) {
            return null;
        }
        return tenant.memo("registered-client:" + rowId, () -> {
            SysOauth2Client row = clientRow(tenant, rowId);
            return isActive(row) ? RegisteredClients.from(row) : null;
        });
    }

    @Override
    public RegisteredClient findByClientId(String clientId) {
        TenantRequestContext tenant = TenantRequestContext.require();
        if (clientId == null || clientId.isBlank()) {
            return null;
        }
        SysOauth2Client row = clients.findActiveByClientId(tenant.tenantId(), clientId);
        if (row == null) {
            return null;
        }
        tenant.remember("client-row:" + row.getId(), row);
        return findById(String.valueOf(row.getId()));
    }

    /**
     * 协议层不写客户端：客户端只经管理入口维护。框架唯一会回写的路径（密钥编码升级）已由
     * {@link ClientSecretPasswordEncoder} 关闭，走到这里说明上游行为变了。
     */
    @Override
    public void save(RegisteredClient registeredClient) {
        throw new UnsupportedOperationException("协议层不写客户端：客户端经管理入口维护");
    }

    /** 指定租户下的客户端行（未删除，不限启用状态）；同一请求内只查一次。 */
    SysOauth2Client clientRow(TenantRequestContext tenant, long rowId) {
        return tenant.memo("client-row:" + rowId,
                () -> clients.selectValidById(tenant.tenantId(), rowId));
    }

    private static long parseId(String id) {
        if (id == null || id.isBlank()) {
            return -1;
        }
        try {
            return Long.parseLong(id);
        }
        catch (NumberFormatException notAnId) {
            return -1;
        }
    }

    private static boolean isActive(SysOauth2Client row) {
        return row != null && Integer.valueOf(1).equals(row.getStatus());
    }

    /** {@code sys_oauth2_client} 行到 {@link RegisteredClient} 的字段映射。 */
    static final class RegisteredClients {

        private static final ClientAuthenticationMethod NONE = ClientAuthenticationMethod.NONE;

        private static final AuthorizationGrantType AUTHORIZATION_CODE =
                new AuthorizationGrantType(OAuth2GrantTypes.AUTHORIZATION_CODE);

        private static final AuthorizationGrantType CLIENT_CREDENTIALS =
                new AuthorizationGrantType(OAuth2GrantTypes.CLIENT_CREDENTIALS);

        private static final AuthorizationGrantType REFRESH_TOKEN =
                new AuthorizationGrantType(OAuth2GrantTypes.REFRESH_TOKEN);

        private RegisteredClients() {
        }

        /** 没有任何受支持授权类型的行映射不出客户端，返回 null（按不存在处理）。 */
        static RegisteredClient from(SysOauth2Client row) {
            boolean confidential = OAuth2GrantTypes.CONFIDENTIAL.equals(row.getClientType());
            List<AuthorizationGrantType> grantTypes = new ArrayList<>();
            for (String grantType : OAuth2GrantTypes.parse(row.getGrantTypes())) {
                // 公开客户端在令牌端点上无法证明身份：存量行里登记的 client_credentials 不映射
                boolean usable = switch (grantType) {
                    case OAuth2GrantTypes.AUTHORIZATION_CODE -> true;
                    case OAuth2GrantTypes.CLIENT_CREDENTIALS -> confidential;
                    case OAuth2GrantTypes.REFRESH_TOKEN -> true;
                    default -> false;
                };
                if (usable) {
                    grantTypes.add(new AuthorizationGrantType(grantType));
                }
            }
            if (grantTypes.isEmpty()) {
                return null;
            }
            RegisteredClient.Builder builder = RegisteredClient.withId(String.valueOf(row.getId()))
                    .clientId(row.getClientId())
                    .clientName(row.getClientName())
                    .clientSettings(ClientSettings.builder()
                            // 公开客户端没有密钥，靠 S256 PKCE 证明授权码的持有者（T-ACCESS-084）
                            .requireProofKey(!confidential)
                            .requireAuthorizationConsent(grantTypes.contains(AUTHORIZATION_CODE))
                            .build())
                    .tokenSettings(TokenSettings.builder()
                            .accessTokenTimeToLive(Duration.ofSeconds(Objects.requireNonNull(row.getAccessTokenTtl())))
                            .refreshTokenTimeToLive(Duration.ofSeconds(Objects.requireNonNull(row.getRefreshTokenTtl())))
                            .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                            .reuseRefreshTokens(false)
                            .build());
            if (confidential) {
                // 存储的是不带 {bcrypt} 前缀的裸 BCrypt 哈希，验密由协议层的 ClientSecretPasswordEncoder 负责
                builder.clientSecret(row.getClientSecret())
                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST);
            }
            else {
                builder.clientAuthenticationMethod(NONE);
            }
            grantTypes.forEach(builder::authorizationGrantType);
            split(row.getRedirectUris()).forEach(builder::redirectUri);
            split(row.getScopes()).forEach(builder::scope);
            return builder.build();
        }

        private static List<String> split(String commaSeparated) {
            List<String> values = new ArrayList<>();
            if (commaSeparated != null) {
                for (String item : commaSeparated.split(",")) {
                    if (!item.isBlank()) {
                        values.add(item.strip());
                    }
                }
            }
            return values;
        }
    }
}
