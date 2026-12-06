package cn.ac.fage.accessmesh.access.tenant.service;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import cn.ac.fage.accessmesh.common.security.TenantSessionStamp;
import org.springframework.stereotype.Component;

/**
 * 租户原生会话的凭据代次维护（T-ACCESS-167）。
 * <p>
 * 令牌会话里的 {@link TenantSessionStamp} 绑定签发时的凭据代次；用户当前代次镜像在该用户的
 * Sa-Token 账号会话（{@code credentialVersion}）。登录与改密都在 sys_user 行锁内写入数据库当前值，
 * 重新登录只会写入不小于旧值的代次，被撤销的旧令牌不会因此复活；用户最后一个令牌登出后
 * Sa-Token 自动删除账号会话，镜像随之消失。
 * </p>
 */
@Component
public class TenantSessionCredentials {

    /**
     * 改密或密码重置后在用户行锁内、事务提交前调用：账号会话镜像新代次，然后续用当前令牌
     * （自助改密——当前会话保持可用）或登出该用户的全部令牌（管理员重置、强制改密）。
     * 未被续用的令牌标记仍是旧代次，下一个请求按会话失效拒绝。
     */
    public void rotate(long userId, long credentialVersion, boolean keepCurrentToken) {
        StpLogic logic = StpUtil.getStpLogic();
        SaSession account = logic.getSessionByLoginId(userId, false);
        if (account != null) account.set(TenantSessionStamp.CREDENTIAL_VERSION, credentialVersion);
        if (keepCurrentToken) {
            SaSession tokenSession = logic.getTokenSession(false);
            if (tokenSession != null) tokenSession.set(TenantSessionStamp.CREDENTIAL_VERSION, credentialVersion);
        } else {
            logic.logout(userId);
        }
    }
}
