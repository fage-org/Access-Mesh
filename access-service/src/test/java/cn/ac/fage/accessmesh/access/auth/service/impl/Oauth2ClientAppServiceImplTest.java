package cn.ac.fage.accessmesh.access.auth.service.impl;

import cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientUpdateReq;
import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import cn.ac.fage.accessmesh.access.auth.mapper.SysOauth2ClientMapper;
import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import com.mybatisflex.core.update.UpdateWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * OAuth2 客户端更新 Clear 分支的最小列写入锁（外部评审 P2 处置）。
 * <p>
 * Clear 请求的 UpdateEntity 只允许携带请求触达列（Clear 显式 NULL + 同请求新值列 +
 * updatedAt），不得回写读取快照中请求未提供的列——否则「A 清空 scopes、B 并发设置
 * audiences」交错下 A 提交会把快照里的旧 audiences（含 NULL）一并写回，覆盖 B 已
 * 提交的值。旧实现全快照复制，本组断言键集时失败，构成行为锁（§2.7 null 不更新）。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class Oauth2ClientAppServiceImplTest {

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ascii", "unicode"})
    void shouldRejectOversizedSecret_withoutPersisting(String kind) {
        String secret = "ascii".equals(kind) ? "a".repeat(73) : "密".repeat(25);
        var req = new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
            "client", secret, "Client", "authorization_code", null, null, null, null, null, 1, "CONFIDENTIAL");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createClient(req))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .hasMessageContaining("72");
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.never()).insert(org.mockito.ArgumentMatchers.any());

        SysOauth2Client existing = existingClient();
        String original = existing.getClientSecret();
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(existing);
        var update = new Oauth2ClientUpdateReq(CLIENT_ROW_ID, secret,
            null, null, null, null, null, null, null, null, null, null, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateClient(update))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .hasMessageContaining("72");
        assertThat(existing.getClientSecret()).isEqualTo(original);
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.never()).update(org.mockito.ArgumentMatchers.any(SysOauth2Client.class));
    }

    private static final Long TENANT = 1L;

    @Test
    void shouldValidateUtf8ByteBoundary_forCreateAndUpdate() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            for (String secret : java.util.List.of("a".repeat(72), "密".repeat(24), "a".repeat(73), "密".repeat(25))) {
                boolean tooLong = secret.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72;
                var create = new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
                    "client", secret, "Client", "authorization_code", null, null, null, null, null, 1, "CONFIDENTIAL");
                var update = new Oauth2ClientUpdateReq(CLIENT_ROW_ID, secret,
                    null, null, null, null, null, null, null, null, null, null, null);
                assertThat(validator.validate(create).stream().anyMatch(v -> v.getMessage().contains("72"))).isEqualTo(tooLong);
                assertThat(validator.validate(update).stream().anyMatch(v -> v.getMessage().contains("72"))).isEqualTo(tooLong);
                if (!tooLong) {
                    service.createClient(create);
                    when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(existingClient());
                    service.updateClient(update);
                }
            }
        }
    }
    private static final Long CLIENT_ROW_ID = 5L;

    @Mock
    private SysOauth2ClientMapper oauth2ClientMapper;
    @Mock
    private AdminPermissionValidator permissionValidator;

    private Oauth2ClientAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new Oauth2ClientAppServiceImpl(oauth2ClientMapper, permissionValidator);
        TenantContextHolder.setTenantId(TENANT);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("scopesClear 最小列写入：仅 scopes=NULL 与 updatedAt，不回写未触达列")
    void scopesClear_writesOnlyTouchedColumns() {
        SysOauth2Client existing = existingClient();
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(existing);

        service.updateClient(new Oauth2ClientUpdateReq(CLIENT_ROW_ID,
            null, null, null, null, null, null, null, null, null,
            null, true, null));

        ArgumentCaptor<SysOauth2Client> captor = ArgumentCaptor.forClass(SysOauth2Client.class);
        verify(oauth2ClientMapper).update(captor.capture());
        Map<String, Object> updates = UpdateWrapper.of(captor.getValue()).getUpdates();
        assertThat(updates).containsOnlyKeys("id", "scopes", "updatedAt");
        assertThat(updates.get("scopes")).isNull();
    }

    @Test
    @DisplayName("清空与同请求新值并存：触达列=新值列+Clear 列+updatedAt")
    void clearWithNewValues_writesOnlyTouchedColumns() {
        SysOauth2Client existing = existingClient();
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(existing);

        service.updateClient(new Oauth2ClientUpdateReq(CLIENT_ROW_ID,
            null, "新名称", null, null, null, null, null, null, null,
            true, null, null));

        ArgumentCaptor<SysOauth2Client> captor = ArgumentCaptor.forClass(SysOauth2Client.class);
        verify(oauth2ClientMapper).update(captor.capture());
        Map<String, Object> updates = UpdateWrapper.of(captor.getValue()).getUpdates();
        assertThat(updates).containsOnlyKeys("id", "clientName", "redirectUris", "updatedAt");
        assertThat(updates.get("clientName")).isEqualTo("新名称");
        assertThat(updates.get("redirectUris")).isNull();
    }

    @Test
    void publicClientRegistrationHasNoStoredSecret() {
        var req = new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
            "public-spa", null, "Public app", "authorization_code,refresh_token",
            "https://app.example/cb", "profile", null, 3600, 604800, 1, "PUBLIC");
        try (var validation = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            assertThat(validation.getValidator().validate(req)).isEmpty();
        }
        service.createClient(req);
        var captor = ArgumentCaptor.forClass(SysOauth2Client.class);
        verify(oauth2ClientMapper).insert(captor.capture());
        assertThat(captor.getValue().getClientType()).isEqualTo("PUBLIC");
        assertThat(captor.getValue().getClientSecret()).isNull();
    }

    @Test
    void confidentialStillRequiresSecretAndPublicCannotAcquireOne() {
        var req = new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
            "private-app", null, "Private app", "authorization_code", null, null, null, null, null, 1, null);
        try (var validation = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            assertThat(validation.getValidator().validate(req)).isNotEmpty();
        }
        var client = existingClient();
        client.setClientType("PUBLIC");
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(client);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateClient(new Oauth2ClientUpdateReq(
            CLIENT_ROW_ID, "secret", null, null, null, null, null, null, null, null, null, null, null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class);
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.never()).update(org.mockito.ArgumentMatchers.any(SysOauth2Client.class));
    }

    @Test
    @DisplayName("授权类型写校验：password 已淘汰、未提供的类型与公开客户端的 client_credentials 一律参数错误，不落库")
    void grantTypesAreValidatedOnCreate() {
        for (var invalid : java.util.List.of(
                new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
                    "legacy", "secret", "Legacy", "password", null, null, null, null, null, 1, "CONFIDENTIAL"),
                new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
                    "mixed", "secret", "Mixed", "authorization_code,password", null, "https://app.example/cb",
                    null, null, null, 1, "CONFIDENTIAL"),
                new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
                    "implicit", "secret", "Implicit", "implicit", null, "https://app.example/cb",
                    null, null, null, 1, "CONFIDENTIAL"),
                new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
                    "spa", null, "SPA", "authorization_code,client_credentials", null, "https://app.example/cb",
                    null, null, null, 1, "PUBLIC"))) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createClient(invalid))
                .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
                .extracting(e -> ((cn.ac.fage.accessmesh.common.exception.BizException) e).getErrorCode())
                .isEqualTo(cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode.ADMIN_INVALID_PARAM.getCode());
        }
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.never())
            .insert(org.mockito.ArgumentMatchers.any());

        // 协议层提供的三种授权类型都可以登记（机密客户端三者齐全，公开客户端取用户委托的两种）
        service.createClient(new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
            "confidential", "secret", "Confidential", "authorization_code,refresh_token,client_credentials",
            "https://app.example/cb", "profile", null, null, null, 1, "CONFIDENTIAL"));
        service.createClient(new cn.ac.fage.accessmesh.access.auth.dto.Oauth2ClientCreateReq(
            "public", null, "Public", "authorization_code,refresh_token",
            "https://app.example/cb", "profile", null, null, null, 1, "PUBLIC"));
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.times(2))
            .insert(org.mockito.ArgumentMatchers.any(SysOauth2Client.class));
    }

    @Test
    @DisplayName("更新时改写授权类型同样校验；不动授权类型的更新不被存量行里的已淘汰取值拦住")
    void grantTypesAreValidatedOnlyWhenRewritten() {
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(existingClient());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.updateClient(new Oauth2ClientUpdateReq(
            CLIENT_ROW_ID, null, null, "refresh_token,password", null, null, null, null, null, null, null, null, null)))
            .isInstanceOf(cn.ac.fage.accessmesh.common.exception.BizException.class)
            .hasMessageContaining("password 授权模式已淘汰");
        org.mockito.Mockito.verify(oauth2ClientMapper, org.mockito.Mockito.never())
            .update(org.mockito.ArgumentMatchers.any(SysOauth2Client.class));

        // 存量行带着已淘汰的取值：停用它（只改 status）不因存量取值被拒
        SysOauth2Client legacy = existingClient();
        legacy.setGrantTypes("authorization_code,password");
        when(oauth2ClientMapper.selectByIdForUpdate(TENANT, CLIENT_ROW_ID)).thenReturn(legacy);
        service.updateClient(new Oauth2ClientUpdateReq(
            CLIENT_ROW_ID, null, null, null, null, null, null, null, null, 0, null, null, null));
        ArgumentCaptor<SysOauth2Client> captor = ArgumentCaptor.forClass(SysOauth2Client.class);
        verify(oauth2ClientMapper).update(captor.capture());
        assertThat(UpdateWrapper.of(captor.getValue()).getUpdates()).containsOnlyKeys("id", "status", "updatedAt");
    }

    private SysOauth2Client existingClient() {
        SysOauth2Client existing = new SysOauth2Client();
        existing.setId(CLIENT_ROW_ID);
        existing.setTenantId(TENANT);
        existing.setClientName("console");
        existing.setGrantTypes("authorization_code");
        existing.setRedirectUris("https://console.example.com/cb");
        existing.setScopes("profile");
        existing.setAudiences("access-service");
        existing.setStatus(1);
        return existing;
    }
}
