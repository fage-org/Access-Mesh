package cn.ac.fage.accessmesh.access.auth.service;

import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessDeniedException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateResolver;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 租户原生会话校验（T-ACCESS-167）：令牌标记（租户代次、凭据代次、强制改密）须与账号会话里的
 * 当前凭据代次、共享门禁同时匹配；门禁键缺失或预阻断时回源数据库，任何不可建立信任的状态均拒绝。
 */
class TenantNativeSessionTest {
    private static final String PATH = "/api/access/user/page";

    private SaTokenConfig previousConfig;
    private SaTokenDao previousDao;
    private SaTokenDaoDefaultImpl dao;
    private RedisTenantGateStore gates;
    private TenantGateResolver resolver;
    private TenantAccessGuard guard;
    private SaSession account;
    private SaSession tokenSession;
    private String token;

    @BeforeEach
    void setup() {
        previousConfig=SaManager.getConfig(); previousDao=SaManager.getSaTokenDao();
        SaManager.setConfig(new SaTokenConfig().setTimeout(3600).setActiveTimeout(-1).setIsPrint(false));
        dao=new SaTokenDaoDefaultImpl(); SaManager.setSaTokenDao(dao);
        token=StpUtil.getStpLogic().createLoginSession(42L);
        account=StpUtil.getSessionByLoginId(42L);
        account.set("tenantId",2L).set(TenantSessionStamp.CREDENTIAL_VERSION,6L);
        tokenSession=StpUtil.getStpLogic().getTokenSessionByToken(token);
        tokenSession.set(TenantSessionStamp.EPOCH,7L).set(TenantSessionStamp.FORCE_RESET,false)
            .set(TenantSessionStamp.CREDENTIAL_VERSION,6L);
        gates=mock(RedisTenantGateStore.class);
        resolver=mock(TenantGateResolver.class);
        guard=new TenantAccessGuard(gates,resolver);
        when(gates.read(2L)).thenReturn(TenantGateState.fromWire("ENABLED|7|3"));
    }

    @AfterEach
    void restore() {
        SaManager.setConfig(previousConfig); SaManager.setSaTokenDao(previousDao); dao.destroy();
    }

    @Test
    void sessionMatchingEpochAndCredentialVersionRemainsUsable() {
        assertThatCode(()->guard.requireNativeSession(2,42,token,PATH)).doesNotThrowAnyException();
        verify(resolver,never()).resolve(anyLong());
    }

    @Test
    void sessionIssuedBeforePasswordChangeIsRejected() {
        // 令牌 A 签发后用户在别处改密：账号会话已是新代次，A 的标记落后即失效（租户代次未变也拒绝）
        account.set(TenantSessionStamp.CREDENTIAL_VERSION,7L);
        assertRejected(401);
        // 改密后续用的当前令牌（标记已刷新到新代次）仍然可用
        tokenSession.set(TenantSessionStamp.CREDENTIAL_VERSION,7L);
        assertThatCode(()->guard.requireNativeSession(2,42,token,PATH)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"tenantEpoch", "credentialVersion", "forceResetPwd"})
    void stampMissingAnyComponentIsRejected(String key) {
        tokenSession.delete(key);
        assertRejected(401);
    }

    @Test
    void accountSessionWithoutCurrentCredentialVersionIsRejected() {
        account.delete(TenantSessionStamp.CREDENTIAL_VERSION);
        assertRejected(401);
    }

    @Test
    void sessionFromBeforeTenantResumeIsRejected() {
        // 停用使租户代次递增：停用前签发的令牌在恢复后仍失效
        when(gates.read(2L)).thenReturn(TenantGateState.fromWire("ENABLED|8|4"));
        assertRejected(401);
    }

    @Test
    void disabledTenantRejectsSession() {
        when(gates.read(2L)).thenReturn(TenantGateState.fromWire("DISABLED|7|3"));
        assertRejected(403);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ENABLED|7", "legacy|ENABLED|token|7"})
    void missingOrMalformedGateRecordIsResolvedFromDatabase(String wire) {
        when(gates.read(2L)).thenReturn(TenantGateState.fromWire(wire));
        when(resolver.resolve(2L)).thenReturn(TenantGateState.fromWire("ENABLED|7|3"));
        assertThatCode(()->guard.requireNativeSession(2,42,token,PATH)).doesNotThrowAnyException();
        verify(resolver).resolve(2L);
    }

    @Test
    void preBlockRecordIsResolvedNotTrusted() {
        // 预阻断记录只说明有状态变更在进行或回滚残留：以数据库已提交事实为准
        when(gates.read(2L)).thenReturn(TenantGateState.fromWire("BLOCKED|7|3"));
        when(resolver.resolve(2L)).thenReturn(TenantGateState.fromWire("DISABLED|8|4"));
        assertRejected(403);
        when(resolver.resolve(2L)).thenReturn(TenantGateState.fromWire("ENABLED|7|3"));
        assertThatCode(()->guard.requireNativeSession(2,42,token,PATH)).doesNotThrowAnyException();
    }

    @Test
    void resolvedRecordWithoutTrustedStateIsUnavailable() {
        // 回源后仍无可信状态（租户已删除或数据库不可读）：按门禁未就绪拒绝，不落到会话失效
        when(gates.read(2L)).thenReturn(TenantGateState.unavailable());
        when(resolver.resolve(2L)).thenReturn(TenantGateState.unavailable());
        assertThatThrownBy(()->guard.requireNativeSession(2,42,token,PATH))
            .isInstanceOf(TenantGateUnavailableException.class);
    }

    @Test
    void resolveFailureOrMissingTenantIsUnavailable() {
        when(gates.read(2L)).thenReturn(TenantGateState.unavailable());
        when(resolver.resolve(2L)).thenReturn(TenantGateState.unavailable());
        assertThatThrownBy(()->guard.requireEnabled(2)).isInstanceOf(TenantGateUnavailableException.class);
        when(resolver.resolve(2L)).thenThrow(new IllegalStateException("database unreachable"));
        assertThatThrownBy(()->guard.requireEnabled(2)).isInstanceOf(TenantGateUnavailableException.class)
            .hasCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    void redisReadFailureIsUnavailableWithoutResolving() {
        when(gates.read(2L)).thenThrow(new IllegalStateException("redis unreachable"));
        assertThatThrownBy(()->guard.requireEnabled(2)).isInstanceOf(TenantGateUnavailableException.class);
        verify(resolver,never()).resolve(anyLong());
    }

    @Test
    void loginGateRequiresCommittedEpoch() {
        assertThatCode(()->guard.requireLoginGate(2,7)).doesNotThrowAnyException();
        assertThatThrownBy(()->guard.requireLoginGate(2,6)).isInstanceOf(TenantAccessDeniedException.class);
    }

    private void assertRejected(int status) {
        assertThatThrownBy(()->guard.requireNativeSession(2,42,token,PATH))
            .isInstanceOfSatisfying(TenantAccessDeniedException.class,
                rejected->assertThat(rejected.status()).isEqualTo(status));
    }
}
