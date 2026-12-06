package cn.ac.fage.accessmesh.access.tenant.service;

import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import org.springframework.stereotype.Component;

/**
 * 租户门禁读取入口：正常流量读共享 Redis；键缺失、格式非法或处于预阻断时回源数据库。
 * 门禁不可建立可信状态时抛 {@link TenantGateUnavailableException}，调用方必须拒绝，不使用旧快照放行。
 */
@Component
public class TenantAccessGuard {
    private final RedisTenantGateStore gates;
    private final TenantGateResolver resolver;

    public TenantAccessGuard(RedisTenantGateStore gates, TenantGateResolver resolver) {
        this.gates = gates;
        this.resolver = resolver;
    }

    public TenantGateState requireEnabled(long tenantId) {
        TenantGateState state = current(tenantId);
        if (state.status() == TenantGateState.Status.UNAVAILABLE) throw new TenantGateUnavailableException();
        if (state.status() == TenantGateState.Status.DISABLED) throw TenantAccessDeniedException.disabled();
        return state;
    }

    public void requireEpoch(long tenantId, Long epoch) {
        if (epoch == null || epoch <= 0) throw TenantAccessDeniedException.expired();
        if (!requireEnabled(tenantId).permitsSession(epoch)) throw TenantAccessDeniedException.expired();
    }

    /** 登录签发前核对门禁与登录事务读到的租户代次一致；与停用并发时不签发新会话。 */
    public void requireLoginGate(long tenantId, long sessionEpoch) {
        if (!requireEnabled(tenantId).permitsSession(sessionEpoch)) throw TenantAccessDeniedException.expired();
    }

    /** 共享门禁的当前事实；不持锁回源，回填受严格代次条件约束，不会覆盖预阻断或更新的状态。 */
    private TenantGateState current(long tenantId) {
        try {
            TenantGateState state = gates.read(tenantId);
            return state.needsResolve() ? resolver.resolve(tenantId) : state;
        } catch (TenantGateUnavailableException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new TenantGateUnavailableException(exception);
        }
    }

    /**
     * 原生会话校验：令牌、账号归属、租户代次与凭据代次（令牌标记须等于账号会话里的当前代次）
     * 全部匹配才放行。任一标记缺失按会话失效处理。
     */
    public void requireNativeSession(long tenantId, long userId, String token, String path) {
        if (token == null || token.isBlank()) throw TenantAccessDeniedException.expired();
        var logic = StpUtil.getStpLogic();
        Object actualUser = logic.getLoginIdByToken(token);
        if (actualUser == null || !String.valueOf(userId).equals(actualUser.toString())
            || logic.getTokenActiveTimeoutByToken(token) == SaTokenDao.NOT_VALUE_EXPIRE) {
            throw TenantAccessDeniedException.expired();
        }
        SaSession account = logic.getSessionByLoginId(String.valueOf(userId), false);
        Object actualTenant = account == null ? null : account.get("tenantId");
        if (actualTenant == null || !String.valueOf(tenantId).equals(actualTenant.toString())) {
            throw TenantAccessDeniedException.expired();
        }
        SaSession tokenSession = logic.getTokenSessionByToken(token, false);
        TenantSessionStamp stamp = tokenSession == null ? null : TenantSessionStamp.from(
            tokenSession.get(TenantSessionStamp.EPOCH), tokenSession.get(TenantSessionStamp.CREDENTIAL_VERSION),
            tokenSession.get(TenantSessionStamp.FORCE_RESET));
        if (stamp == null) throw TenantAccessDeniedException.expired();
        // 门禁结论在前：租户停用是 403，令牌标记落后才是会话失效
        TenantGateState gate = requireEnabled(tenantId);
        if (!stamp.admits(gate, TenantSessionStamp.currentCredentialVersion(
            account.get(TenantSessionStamp.CREDENTIAL_VERSION)))) {
            throw TenantAccessDeniedException.expired();
        }
        if (stamp.forceResetPwd() && !TenantSessionStamp.allowsForcedReset(path)) {
            throw TenantAccessDeniedException.passwordChangeRequired();
        }
    }

    public void requireSignedUser(long tenantId, long userId, String bearer, String path) {
        if (bearer == null) requireEnabled(tenantId);
        else requireNativeSession(tenantId, userId, bearer, path);
    }

    public long captureSessionEpoch(long tenantId) {
        String token = StpUtil.getTokenValue();
        requireNativeSession(tenantId, StpUtil.getLoginIdAsLong(), token, "/api/access/auth/oauth2/authorize");
        SaSession session = StpUtil.getStpLogic().getTokenSession(false);
        TenantSessionStamp stamp = session == null ? null : TenantSessionStamp.from(
            session.get(TenantSessionStamp.EPOCH), session.get(TenantSessionStamp.CREDENTIAL_VERSION),
            session.get(TenantSessionStamp.FORCE_RESET));
        if (stamp == null) throw TenantAccessDeniedException.expired();
        return stamp.epoch();
    }
}
