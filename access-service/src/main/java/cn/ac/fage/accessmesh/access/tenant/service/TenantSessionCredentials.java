package cn.ac.fage.accessmesh.access.tenant.service;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import org.springframework.stereotype.Component;

/**
 * 租户原生会话的凭据代次维护（T-ACCESS-167，阶段一评审方案 A 收口）。
 * <p>
 * 令牌会话里的 {@link TenantSessionStamp} 绑定签发时的凭据代次；用户当前代次镜像在该用户的
 * Sa-Token 账号会话（{@code credentialVersion}）。登录在 sys_user 行锁内写入数据库当前值；
 * 改密与密码重置统一递增凭据代次并登出该用户的全部旧会话（无论自助改密、强制改密、管理员重置还是
 * 平台重置首管理员密码），避免事务回滚或局部写失败导致凭据代次倒挂或旧会话复活。
 * </p>
 */
@Component
public class TenantSessionCredentials {

    /**
     * 改密或密码重置后调用：先更新账号会话镜像（若仍存在），再登出该用户的全部令牌。
     * 即使登出半途异常，旧令牌也会因凭据代次落后被拒绝；即使主事务随后回滚，最坏结果也只是
     * 要求用户重新登录，不会出现旧会话复活。
     */
    public void rotate(long userId, long credentialVersion) {
        StpLogic logic = StpUtil.getStpLogic();
        SaSession account = logic.getSessionByLoginId(userId, false);
        if (account != null) account.set(TenantSessionStamp.CREDENTIAL_VERSION, credentialVersion);
        logic.logout(userId);
    }
}
