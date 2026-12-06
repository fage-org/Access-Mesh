package cn.ac.fage.accessmesh.access.it;

import cn.ac.fage.accessmesh.access.tenant.entity.SysTenant;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessGuard;
import cn.ac.fage.accessmesh.common.security.RedisTenantGateStore;
import cn.ac.fage.accessmesh.common.security.TenantGateState;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import cn.dev33.satoken.stp.StpUtil;

/** 非租户生命周期测试的明确前提：已开通、启用且代次为 1；生命周期本身由真实链验证。 */
public final class TenantTestSupport {
    public static final String CODE="fixture-tenant";
    private TenantTestSupport() {}
    public static TenantAccessGuard activeGuard() {
        var guard=org.mockito.Mockito.mock(TenantAccessGuard.class);
        org.mockito.Mockito.lenient().when(guard.requireEnabled(org.mockito.ArgumentMatchers.anyLong()))
            .thenReturn(enabled());
        org.mockito.Mockito.lenient().when(guard.captureSessionEpoch(org.mockito.ArgumentMatchers.anyLong())).thenReturn(1L);
        return guard;
    }
    public static TenantGateState enabled() { return TenantGateState.fromWire("ENABLED|1|1"); }
    public static SysTenant activeTenant() {
        SysTenant tenant=new SysTenant();
        tenant.setId(1L); tenant.setCode(CODE); tenant.setName("Fixture tenant"); tenant.setStatus(1);
        tenant.setSessionEpoch(1L); tenant.setGateRevision(1L);
        return tenant;
    }
    /** 非生命周期 PG 测试显式登记的已启用租户前提，不修改生产兜底。门禁记录带过期时间，过期后由读路径按需回源。 */
    public static void enableFixture(org.springframework.jdbc.core.JdbcTemplate jdbc,
                                     org.springframework.data.redis.core.StringRedisTemplate redis,long tenantId) {
        String code=tenantId==1?CODE:CODE+"-"+tenantId;
        jdbc.update("INSERT INTO sys_tenant(id,code,name,status,session_epoch) VALUES (?,?,?,1,1) ON CONFLICT (id) DO NOTHING",tenantId,code,"Fixture");
        publish(tenantId,redis);
    }
    /**
     * 测试直接签发的令牌补齐认证标记（代次 1、凭据代次 1、非强制改密）与账号会话镜像。
     * 只适用于凭据代次仍为默认值的夹具用户；经真实改密入口改过密的用户须走真实登录。
     */
    public static void stampSession(String token,org.springframework.data.redis.core.StringRedisTemplate redis,long tenantId) {
        publish(tenantId,redis);
        var logic=StpUtil.getStpLogic();
        Object loginId=logic.getLoginIdByToken(token);
        logic.getTokenSessionByToken(token).set(TenantSessionStamp.EPOCH,1L).set(TenantSessionStamp.FORCE_RESET,false)
            .set(TenantSessionStamp.CREDENTIAL_VERSION,1L);
        if(loginId!=null) logic.getSessionByLoginId(loginId,false).set(TenantSessionStamp.CREDENTIAL_VERSION,1L);
    }
    private static void publish(long tenantId,org.springframework.data.redis.core.StringRedisTemplate redis) {
        // 同代次重复发布会被严格条件拒绝（返回 false），对夹具无影响
        new RedisTenantGateStore(redis).publish(tenantId,enabled());
    }
}
