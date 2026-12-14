package cn.ac.fage.accessmesh.access.auth.service.impl;

import cn.ac.fage.accessmesh.access.audit.aop.OperationLog;
import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.auth.dto.CaptchaResp;
import cn.ac.fage.accessmesh.access.auth.dto.PlatformAccountResp;
import cn.ac.fage.accessmesh.access.auth.dto.PlatformLoginReq;
import cn.ac.fage.accessmesh.access.auth.dto.PlatformLoginResp;
import cn.ac.fage.accessmesh.access.auth.dto.PlatformPasswordReq;
import cn.ac.fage.accessmesh.access.auth.security.AuthFailureLog;
import cn.ac.fage.accessmesh.access.auth.security.AuthRateLimiter;
import cn.ac.fage.accessmesh.access.auth.security.LoginChallengeSupport;
import cn.ac.fage.accessmesh.access.auth.security.LoginFailureStore;
import cn.ac.fage.accessmesh.access.auth.security.PlatformAccountGuard;
import cn.ac.fage.accessmesh.access.auth.security.PlatformActor;
import cn.ac.fage.accessmesh.access.auth.security.PlatformSessionService;
import cn.ac.fage.accessmesh.access.auth.service.AuthAppService;
import cn.ac.fage.accessmesh.access.auth.service.PlatformAuthAppService;
import cn.ac.fage.accessmesh.access.auth.service.domain.PlatformAccountDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.CredentialPasswords;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.dev33.satoken.secure.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PlatformAuthAppServiceImpl implements PlatformAuthAppService {
    private static final Logger log = LoggerFactory.getLogger(PlatformAuthAppServiceImpl.class);
    private final PlatformAccountDomainService accounts;
    private final PlatformAccountGuard guard;
    private final PlatformSessionService sessions;
    private final PlatformAuditDomainService audit;
    private final LoginFailureStore failures;
    private final StringRedisTemplate redis;
    private final AuthAppService authentication;
    private final AuthRateLimiter rateLimiter;
    public PlatformAuthAppServiceImpl(PlatformAccountDomainService accounts, PlatformAccountGuard guard,
        PlatformSessionService sessions, PlatformAuditDomainService audit, LoginFailureStore failures,
        StringRedisTemplate redis, AuthAppService authentication, AuthRateLimiter rateLimiter) {
        this.accounts = accounts;
        this.guard = guard;
        this.sessions = sessions;
        this.audit = audit;
        this.failures = failures;
        this.redis = redis;
        this.authentication = authentication;
        this.rateLimiter = rateLimiter;
    }
    public CaptchaResp captcha() { return authentication.generateCaptcha(); }

    /**
     * 无外层数据库事务；令牌携带本次验密的代次，交错重置不会使旧凭据获权。
     * <p>
     * 顺序（T-ACCESS-182）：限流 → 验证码 → 临时锁定 → 账号加载与验密 → 停用 → 签发会话。
     * 先判锁再验密：锁定期内不加载账号、不执行 BCrypt，密码对错一律 10004（计数键不区分账号是否存在），
     * 被前置拦截的请求不再计数；未锁定时停用提示仍只在密码正确后披露。
     * </p>
     */
    public PlatformLoginResp login(PlatformLoginReq req) {
        // 限流先于一切业务处理（验证码消费、账号加载、验密），也不写平台失败审计：超限请求没有进入登录编排
        rateLimiter.check(AuthRateLimiter.Scene.PLATFORM_LOGIN, AuthFailureLog.clientIp(), req.username());
        try {
            LoginChallengeSupport.validate(redis, req.captchaId(), req.captchaCode());
            if (failures.isPlatformLocked(req.username())) throw error(AccessErrorCode.USER_LOCKED);
            var account = accounts.findByUsername(req.username());
            // 等成本 dummy 比对（T-PERM-110 时间侧信道）：账号不存在/无哈希分支燃烧一次
            // 与真实验密同档的 BCrypt 后仍同码拒绝——计时不再泄露账号存在性
            if (account == null || account.getPassword() == null) {
                CredentialPasswords.dummyCheck(req.password());
            }
            if (account == null || account.getPassword() == null || !BCrypt.checkpw(req.password(), account.getPassword())) {
                failures.recordPlatformFailure(req.username());
                throw error(AccessErrorCode.PASSWORD_INCORRECT);
            }
            if (!Integer.valueOf(1).equals(account.getStatus())) throw error(AccessErrorCode.USER_DISABLED);
            failures.clearPlatform(req.username());
            String token = sessions.issue(account);
            try {
                audit.record(new PlatformActor(account.getId(), account.getUsername()), null, "platform_account",
                    String.valueOf(account.getId()), "PLATFORM_LOGIN", "SUCCESS", "平台登录成功");
            } catch (RuntimeException exception) {
                try { sessions.logout(token); } catch (RuntimeException cleanup) { exception.addSuppressed(cleanup); }
                throw exception;
            }
            return new PlatformLoginResp(token, sessions.expiresIn(token), PlatformAccountResp.from(account));
        } catch (BizException exception) {
            try {
                audit.record(null, null, "platform_login", req.username(), "PLATFORM_LOGIN", "FAILURE",
                    "平台登录失败(code=" + exception.getErrorCode() + ")");
            } catch (RuntimeException auditFailure) {
                log.warn("Platform login failure audit unavailable", auditFailure);
            }
            throw exception;
        }
    }
    public void logout(String token) { sessions.logout(token); }
    public PlatformAccountResp me() { return PlatformAccountResp.from(guard.requireAccount(true)); }

    @Transactional(rollbackFor = Exception.class, isolation = Isolation.READ_COMMITTED)
    @OperationLog(action = "PLATFORM_PASSWORD_CHANGE", targetType = "platform_account", targetId = "'self'")
    public void changePassword(PlatformPasswordReq req) {
        guard.requireAccount(true);
        accounts.lockManagement();
        var account = guard.requireAccount(true);
        if (!BCrypt.checkpw(req.oldPassword(), account.getPassword())) throw error(AccessErrorCode.PASSWORD_INCORRECT);
        // 先字节后哈希（T-PERM-110）：超 BCrypt 72 字节上限的密码明确拒绝，不与强度不足混码
        if (CredentialPasswords.exceedsBcryptByteLimit(req.newPassword())) throw error(AccessErrorCode.PASSWORD_TOO_LONG);
        if (!CredentialPasswords.isValid(req.newPassword())) throw error(AccessErrorCode.PASSWORD_TOO_WEAK);
        if (Boolean.TRUE.equals(account.getForceResetPwd()) && BCrypt.checkpw(req.newPassword(), account.getPassword())) {
            throw error(AccessErrorCode.PASSWORD_UNCHANGED);
        }
        accounts.updatePassword(account.getId(), BCrypt.hashpw(req.newPassword()), false, account.getId());
        audit.record(new PlatformActor(account.getId(), account.getUsername()), null, "platform_account",
            String.valueOf(account.getId()), "PLATFORM_PASSWORD_CHANGE", "SUCCESS", "平台账号自助改密");
    }
    private static BizException error(AccessErrorCode code) { return new BizException(code.getCode(), code.getMessage()); }
}
