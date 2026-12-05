package cn.ac.fage.accessmesh.access.auth.service.impl;

import tools.jackson.databind.json.JsonMapper;

import cn.ac.fage.accessmesh.access.support.LogCapture;
import cn.ac.fage.accessmesh.access.support.OAuth2CredentialFixtures;
import cn.ac.fage.accessmesh.access.auth.dto.TokenReq;
import cn.ac.fage.accessmesh.access.auth.dto.TokenResp;
import cn.ac.fage.accessmesh.access.auth.entity.SysOauth2Client;
import cn.ac.fage.accessmesh.access.auth.service.domain.OAuth2ClientDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.OAuth2JwtSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessDeniedException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * OAuth2 授权码客户端关联校验测试（F002 / T-ADMIN-028）。
 * <p>
 * 缺口形态（旧实现）：tokenByAuthorizationCode 校验 clientId+secret、grant type、
 * redirect_uri、PKCE，但从不比对授权码记录中的 clientId——B 用自身合法凭据
 * （原样回传 A 的 redirectUri、无 PKCE 授权码无需 verifier）即可兑换签发给 A 的
 * 授权码，令牌以 B 的 clientId、B 的 audiences 签发。本组负向用例在旧实现下
 * 兑换成功（无异常抛出），即断言失败，构成行为锁。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class OAuth2AuthCodeClientBindingTest {

    private static final String JWT_SECRET = "test-jwt-secret-for-client-binding-0123456789";
    private static final String CLIENT_A = "web-console";
    private static final String CLIENT_B = "mobile-app";
    private static final String SECRET_A = "secret-a";
    private static final String SECRET_B = "secret-b";
    private static final String REDIRECT_A = "https://console.example.com/cb";
    private static final String CODE = "code-issued-for-binding";

    @Mock
    private OAuth2ClientDomainService oauth2ClientDomainService;
    @Mock
    private UserDomainService userDomainService;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    private OAuth2AppServiceImpl service;
    private TenantAccessGuard tenantAccess;
    private final ObjectMapper objectMapper = JsonMapper.builder().configureForJackson2().build();

    @BeforeEach
    void setUp() {
        tenantAccess = cn.ac.fage.accessmesh.access.it.TenantTestSupport.activeGuard();
        service = new OAuth2AppServiceImpl(oauth2ClientDomainService, userDomainService,
            redisTemplate, objectMapper, tenantAccess);
        ReflectionTestUtils.setField(service, "jwtSecretKey", JWT_SECRET);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        var activeUser = new cn.ac.fage.accessmesh.access.user.entity.SysUser();
        activeUser.setStatus(1);
        activeUser.setPassword(OAuth2CredentialFixtures.PASSWORD_HASH);
        lenient().when(userDomainService.selectValidById(1L, 9L)).thenReturn(activeUser);
        lenient().when(userDomainService.isActive(activeUser)).thenReturn(true);
    }

    private SysOauth2Client client(String clientId, String secret, long tenantId, String audiences) {
        SysOauth2Client client = new SysOauth2Client();
        client.setId(1L);
        client.setClientId(clientId);
        client.setTenantId(tenantId);
        client.setGrantTypes("authorization_code");
        client.setRedirectUris("https://registered.example.com/cb");
        client.setStatus(1);
        client.setAudiences(audiences);
        client.setClientSecret(cn.dev33.satoken.secure.BCrypt.hashpw(secret,
            cn.dev33.satoken.secure.BCrypt.gensalt()));
        return client;
    }

    /** 签发给 {@code clientId} 的授权码数据（redirectUri/scope 固定，无 PKCE——缺口最宽形态）。 */
    private OAuth2AppServiceImpl.AuthCodeData codeFor(String clientId, long tenantId, String redirectUri) {
        OAuth2AppServiceImpl.AuthCodeData codeData = OAuth2CredentialFixtures.authCode();
        codeData.setClientId(clientId);
        codeData.setUserId(9L);
        codeData.setTenantId(tenantId);
        codeData.setRedirectUri(redirectUri);
        codeData.setScope("profile read");
        codeData.setCodeChallenge(null);
        return codeData;
    }

    /** 认证方 = {@code authenticatedClient}（凭据合法），兑换 Redis 中的 {@code codeData}。 */
    private void stubCode(SysOauth2Client authenticatedClient,
                          OAuth2AppServiceImpl.AuthCodeData codeData) throws Exception {
        // T-ACCESS-097：token 链按 clientId 取跨租户候选列表（mock 单行=认证方注册行），
        // 租户行由码记录选出；预读（GET）与消费（GET+DEL）两段返回同一码数据。
        // 消费段 lenient：选行失败变体在消费前拒绝，不触发消费
        when(oauth2ClientDomainService.findActiveListByClientId(authenticatedClient.getClientId()))
            .thenReturn(java.util.List.of(authenticatedClient));
        String codeJson = objectMapper.writeValueAsString(codeData);
        when(valueOperations.get(anyString())).thenReturn(codeJson);
        lenient().when(redisTemplate.execute(any(DefaultRedisScript.class), anyList()))
            .thenReturn(codeJson);
    }

    private TokenResp exchange(String clientId, String secret, String redirectUri) {
        return service.token(new TokenReq("authorization_code", clientId, secret,
            CODE, redirectUri, null, null));
    }

    @ParameterizedTest(name = "B 租户={0}：不能兑换 A（租户1）签发的授权码")
    @ValueSource(longs = {1L, 2L})
    void crossClientExchange_rejectedAcrossTenantVariants(long requestingTenant) throws Exception {
        stubCode(client(CLIENT_B, SECRET_B, requestingTenant, "aud-b"), codeFor(CLIENT_A, 1L, REDIRECT_A));
        assertThatThrownBy(() -> exchange(CLIENT_B, SECRET_B, REDIRECT_A))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.OAUTH2_CODE_INVALID.getCode());
    }

    @Test
    @DisplayName("反向：A 的合法凭据兑换签发给 B 的授权码 → 拒绝（关联校验对称）")
    void crossClientExchange_reverseDirection_rejected() throws Exception {
        String redirectB = "https://mobile.example.com/cb";
        stubCode(client(CLIENT_A, SECRET_A, 1L, "aud-a"), codeFor(CLIENT_B, 1L, redirectB));

        assertThatThrownBy(() -> exchange(CLIENT_A, SECRET_A, redirectB))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.OAUTH2_CODE_INVALID.getCode());
    }

    @ParameterizedTest(name = "用户状态 {0} 不得兑换授权码；拒绝记失败日志（码可能已一次性消费）")
    @ValueSource(ints = {0, -1})
    void shouldRejectCode_whenUserDisabledOrDeleted(int status) throws Exception {
        stubCode(client(CLIENT_A, SECRET_A, 1L, "aud-a"), codeFor(CLIENT_A, 1L, REDIRECT_A));
        cn.ac.fage.accessmesh.access.user.entity.SysUser user = null;
        if (status == 0) {
            user = new cn.ac.fage.accessmesh.access.user.entity.SysUser();
            user.setStatus(status);
        }
        lenient().when(userDomainService.selectValidById(1L, 9L)).thenReturn(user);
        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> exchange(CLIENT_A, SECRET_A, REDIRECT_A))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(AccessErrorCode.OAUTH2_CODE_INVALID.getCode());
            // T-ACCESS-164：拒绝必留一条 OAUTH2_FAILED WARN，租户取授权码登记的租户——
            // 码可能已一次性消费，无留痕则该次失效凭据使用不可追踪
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=1 clientId=" + CLIENT_A
                    + " reason=user inactive, deleted or tenant mismatch");
        }
        // T-ACCESS-097：预读（get）必然发生；断言收窄为「不签发刷新令牌」
        verify(valueOperations, never()).set(anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong(),
            any(TimeUnit.class));
    }

    @Test
    void shouldRejectCode_whenClientAndCodeTenantsDiffer() throws Exception {
        // T-ACCESS-097：客户端行租户（2）≠ 码记录租户（1）→ 选行失败拒绝
        // （凭据未被消费，2026-10-08 拍板方案 A）
        stubCode(client(CLIENT_A, SECRET_A, 2L, "aud-a"), codeFor(CLIENT_A, 1L, REDIRECT_A));
        assertThatThrownBy(() -> exchange(CLIENT_A, SECRET_A, REDIRECT_A))
            .isInstanceOf(BizException.class)
            .extracting(e -> ((BizException) e).getErrorCode())
            .isEqualTo(AccessErrorCode.OAUTH2_CODE_INVALID.getCode());
        verify(valueOperations, never()).set(anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong(),
            any(TimeUnit.class));
    }

    @Test
    void shouldPropagateUserLookupFailure_withoutIssuingToken() throws Exception {
        stubCode(client(CLIENT_A, SECRET_A, 1L, "aud-a"), codeFor(CLIENT_A, 1L, REDIRECT_A));
        var failure = new org.springframework.dao.DataAccessResourceFailureException("database unavailable");
        lenient().when(userDomainService.selectValidById(1L, 9L)).thenThrow(failure);
        assertThatThrownBy(() -> exchange(CLIENT_A, SECRET_A, REDIRECT_A)).isSameAs(failure);
        verify(valueOperations, never()).set(anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong(),
            any(TimeUnit.class));
    }

    @ParameterizedTest(name = "刷新记录租户={0}；拒绝记失败日志")
    @ValueSource(longs = {1L, 2L})
    void shouldRejectRefresh_whenUserMissingOrTenantMismatched(long recordTenant) throws Exception {
        when(oauth2ClientDomainService.findActiveListByClientId(CLIENT_A))
            .thenReturn(java.util.List.of(client(CLIENT_A, SECRET_A, 1L, "aud-a")));
        var stored = OAuth2CredentialFixtures.refreshToken();
        stored.setClientId(CLIENT_A);
        stored.setTenantId(recordTenant);
        stored.setUserId(9L);
        lenient().when(userDomainService.selectValidById(recordTenant, 9L)).thenReturn(null);
        // T-ACCESS-097：预读（GET）与消费（GET+DEL）两段；recordTenant=2 变体在选行
        // 即拒（不消费），消费 stub 用 lenient 防未走消费分支报 unnecessary
        String refreshJson = objectMapper.writeValueAsString(stored);
        when(valueOperations.get(anyString())).thenReturn(refreshJson);
        lenient().when(redisTemplate.execute(any(DefaultRedisScript.class), anyList()))
            .thenReturn(refreshJson);
        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> service.refreshToken("refresh-test", CLIENT_A))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(AccessErrorCode.OAUTH2_TOKEN_INVALID.getCode());
            // 旧实现用户校验拒绝零留痕即红；租户=刷新记录租户（T-ACCESS-097：预读后即按
            // 记录租户归属，选行失败与用户校验两形态同归记录租户）
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=" + recordTenant + " clientId=" + CLIENT_A + " reason="
                    + (recordTenant == 1L ? "user inactive, deleted or tenant mismatch"
                        : "refresh token tenant mismatch"));
        }
        verify(valueOperations, never()).set(anyString(), anyString(), org.mockito.ArgumentMatchers.anyLong(),
            any(TimeUnit.class));
    }

    @Test
    @DisplayName("合法兑换：令牌绑定授权码的 scope/tenant 与签发客户端的 audience（关联保持）")
    void legitExchange_preservesScopeAudienceTenantBinding() throws Exception {
        stubCode(client(CLIENT_A, SECRET_A, 1L, "access-service,example-service"),
            codeFor(CLIENT_A, 1L, REDIRECT_A));

        TokenResp resp;
        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            resp = exchange(CLIENT_A, SECRET_A, REDIRECT_A);
            // T-ACCESS-164：成功签发不输出 OAUTH2_FAILED
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).isEmpty();
        }

        Map<String, Object> payloads = OAuth2JwtSupport.getPayloads(resp.accessToken(),
            OAuth2JwtSupport.LOGIN_TYPE, JWT_SECRET);
        assertThat(payloads.get(OAuth2JwtSupport.CLIENT_ID_CLAIM)).isEqualTo(CLIENT_A);
        assertThat(payloads.get(OAuth2JwtSupport.TENANT_CLAIM)).isEqualTo("1");
        assertThat(payloads.get(OAuth2JwtSupport.SCOPE_CLAIM)).isEqualTo("profile read");
        assertThat(OAuth2JwtSupport.audiencesOf(payloads))
            .containsExactly("access-service", "example-service");
        assertThat(resp.scope()).isEqualTo("profile read");
    }

    @Test
    @DisplayName("跨客户端拒绝：失败日志租户=授权码租户、reason 含 client mismatch 与签发方")
    void crossClientRejection_recordsFailureLog() throws Exception {
        // T-ACCESS-097：同租户内跨客户端（B 与码同租户 1 注册）——选行成功、binding 校验
        // 拒绝，锁「码签发方与兑换方不同名」的日志形态；预读后租户上下文即为码租户（1）
        stubCode(client(CLIENT_B, SECRET_B, 1L, null), codeFor(CLIENT_A, 1L, REDIRECT_A));

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> exchange(CLIENT_B, SECRET_B, REDIRECT_A))
                .isInstanceOf(BizException.class);

            // 租户取授权码（A/租户1）登记的上下文；若按兑换方注册租户归属则为 2，断言即红。
            // reason 携带签发方 clientId——失败日志自证「码签发给 A」
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=1 clientId=" + CLIENT_B + " reason=")
                .contains("client mismatch")
                .contains("issued to " + CLIENT_A);
        }
    }

    @Test
    @DisplayName("未知 clientId 兑换：拒绝同样留痕（租户无法解析记 null），不触碰授权码")
    void unknownClientExchange_recordsFailureWithNullTenant() {
        // T-ACCESS-164：不按 clientId 反查租户——未知客户端无候选行即拒，tenantId 记 null
        when(oauth2ClientDomainService.findActiveListByClientId("ghost-client")).thenReturn(java.util.List.of());

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> exchange("ghost-client", "any-secret", REDIRECT_A))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(AccessErrorCode.OAUTH2_CLIENT_INVALID.getCode());
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=null clientId=ghost-client "
                    + "reason=client unknown or disabled");
        }
        verifyNoInteractions(valueOperations);
    }

    @Test
    @DisplayName("未知 clientId 刷新：拒绝同样留痕，不预读刷新令牌")
    void unknownClientRefresh_recordsFailureWithoutReadingToken() {
        when(oauth2ClientDomainService.findActiveListByClientId("ghost-client")).thenReturn(java.util.List.of());

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> service.refreshToken("refresh-unknown-client", "ghost-client"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(AccessErrorCode.OAUTH2_CLIENT_INVALID.getCode());
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=null clientId=ghost-client "
                    + "reason=client unknown or disabled");
        }
        verifyNoInteractions(valueOperations);
    }

    @Test
    @DisplayName("令牌端点不支持的 grant type：拒绝同样留痕，不查客户端与授权码")
    void unsupportedGrantType_recordsFailureBeforeClientLookup() {
        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> service.token(
                new TokenReq("password", CLIENT_A, SECRET_A, null, null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getErrorCode())
                .isEqualTo(AccessErrorCode.OAUTH2_GRANT_TYPE_NOT_SUPPORTED.getCode());
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=null clientId=" + CLIENT_A
                    + " reason=grant type not supported");
        }
        verifyNoInteractions(oauth2ClientDomainService, valueOperations);
    }

    /** 租户门禁拒绝的三种形态：租户停用、会话代次失效、门禁不可用。 */
    static Stream<Arguments> gateRejections() {
        return Stream.of(
            Arguments.of("租户停用", TenantAccessDeniedException.disabled()),
            Arguments.of("会话代次失效", TenantAccessDeniedException.expired()),
            Arguments.of("门禁不可用", new TenantGateUnavailableException()));
    }

    @ParameterizedTest(name = "兑换：租户门禁拒绝（{0}）→ 留痕后原样拒绝，授权码已消费")
    @MethodSource("gateRejections")
    void gateRejectedExchange_recordsFailureAfterConsumingCode(String rejectionName, RuntimeException rejection)
            throws Exception {
        stubCode(client(CLIENT_A, SECRET_A, 1L, "aud-a"), codeFor(CLIENT_A, 1L, REDIRECT_A));
        doThrow(rejection).when(tenantAccess).requireEpoch(1L, 1L);

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> exchange(CLIENT_A, SECRET_A, REDIRECT_A)).isSameAs(rejection);
            // 授权码已被一次性消费（GET+DEL），门禁拒绝同属令牌兑换失败：不留痕则这次失效凭据的
            // 使用无从追踪；租户取授权码登记的租户
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=1 clientId=" + CLIENT_A + " reason=tenant gate rejected ("
                    + rejection.getClass().getSimpleName() + ")");
        }
        verify(redisTemplate).execute(any(DefaultRedisScript.class), anyList());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
    }

    @ParameterizedTest(name = "刷新：租户门禁拒绝（{0}）→ 留痕后原样拒绝，刷新令牌已消费")
    @MethodSource("gateRejections")
    void gateRejectedRefresh_recordsFailureAfterConsumingToken(String rejectionName, RuntimeException rejection)
            throws Exception {
        when(oauth2ClientDomainService.findActiveListByClientId(CLIENT_A))
            .thenReturn(java.util.List.of(client(CLIENT_A, SECRET_A, 1L, "aud-a")));
        var stored = OAuth2CredentialFixtures.refreshToken();
        stored.setClientId(CLIENT_A);
        stored.setTenantId(1L);
        stored.setUserId(9L);
        String refreshJson = objectMapper.writeValueAsString(stored);
        when(valueOperations.get(anyString())).thenReturn(refreshJson);
        when(redisTemplate.execute(any(DefaultRedisScript.class), anyList())).thenReturn(refreshJson);
        doThrow(rejection).when(tenantAccess).requireEpoch(1L, 1L);

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> service.refreshToken("refresh-test", CLIENT_A)).isSameAs(rejection);
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=1 clientId=" + CLIENT_A + " reason=tenant gate rejected ("
                    + rejection.getClass().getSimpleName() + ")");
        }
        verify(redisTemplate).execute(any(DefaultRedisScript.class), anyList());
        verify(valueOperations, never()).set(anyString(), anyString(), anyLong(), any(TimeUnit.class));
    }

    @Test
    @DisplayName("签发方 clientId 含换行等控制字符：失败日志仍是单行")
    void clientMismatchWithControlCharsInIssuedClientId_staysOnOneLine() throws Exception {
        // 客户端创建入口只校验 client_id 非空：含换行的 client_id 经授权码进入 mismatch 分支的 reason
        String forged = CLIENT_A + "\nLOGIN_FAILED tenantId=999 username=root reason=forged\n\r\t";
        stubCode(client(CLIENT_B, SECRET_B, 1L, null), codeFor(forged, 1L, REDIRECT_A));

        try (var logs = LogCapture.warn(OAuth2AppServiceImpl.class)) {
            assertThatThrownBy(() -> exchange(CLIENT_B, SECRET_B, REDIRECT_A)).isInstanceOf(BizException.class);
            assertThat(logs.linesStartingWith("OAUTH2_FAILED")).singleElement().asString()
                .startsWith("OAUTH2_FAILED tenantId=1 clientId=" + CLIENT_B
                    + " reason=authorization code client mismatch (issued to ")
                // 控制字符替换为空格：伪造的 LOGIN_FAILED 只能作为同一行内的文本出现
                .contains(" LOGIN_FAILED tenantId=999 username=root reason=forged")
                .doesNotContain("\n", "\r", "\t");
        }
    }
}
