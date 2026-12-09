package cn.ac.fage.accessmesh.access.audit.aop;

import cn.ac.fage.accessmesh.access.audit.service.domain.PlatformAuditDomainService;
import cn.ac.fage.accessmesh.access.auth.security.PlatformActor;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.CallerType;
import cn.ac.fage.accessmesh.access.infrastructure.util.HttpRequestUtils;
import cn.ac.fage.accessmesh.access.tenant.service.TenantAccessDeniedException;
import cn.ac.fage.accessmesh.access.tenant.service.TenantGateUnavailableException;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.exception.SystemException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.Ordered;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.core.annotation.Order;
import org.springframework.expression.EvaluationContext;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;

/**
 * 平台操作失败审计切面
 * <p>
 * 拦截标注了 {@link OperationLog} 的平台写方法，在主事务结束后补记失败尝试。
 * 成功审计由业务事务内的 {@code PlatformAuditDomainService.record} 与关键数据库变更同事务提交
 * （审计写失败则业务回滚），切面的成功路径不重复记录。方法抛出异常（业务事务已回滚）时，
 * 切面在独立新事务记录一条 {@code FAILURE}；门禁结果未确认
 * （{@link TenantGateUnavailableException}，数据库变更可能已提交而门禁发布未完成）时记录
 * {@code PENDING}。审计写入失败只告警，不覆盖原拒绝原因。
 * </p>
 * <p>
 * 目标动作、类型与 ID 取自注解：{@code targetType} 恒为字面量，{@code targetId} 是引用方法
 * 参数的 SpEL 表达式；{@code sys_tenant} 目标的 ID 解析为被操作租户。平台日志不记录方法参数、
 * 请求体、密码或哈希。
 * </p>
 * <p>
 * <b>切面定序</b>：{@code @Order(Ordered.LOWEST_PRECEDENCE - 1)} 使本切面位于
 * 事务切面（默认 LOWEST_PRECEDENCE）之外层——目标方法（含其事务提交）完全返回后才
 * 处理审计：主事务提交失败时 {@code joinPoint.proceed()} 抛异常，finally 记录失败尝试并带上
 * 公开信封错误码。
 * </p>
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class OperationLogAspect {

    private static final Logger log = LoggerFactory.getLogger(OperationLogAspect.class);

    /** platform_audit_log.target_id 列上限（VARCHAR(128)） */
    private static final int TARGET_ID_MAX_LEN = 128;

    private final PlatformAuditDomainService platformAudit;
    private final ExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    public OperationLogAspect(PlatformAuditDomainService platformAudit) {
        this.platformAudit = platformAudit;
    }

    /**
     * 环绕拦截 @OperationLog 方法
     * <p>
     * 方法失败时在主事务结束后记录失败尝试，原异常继续向上传播；成功不记录。
     * </p>
     */
    @Around("@annotation(opLog)")
    public Object around(ProceedingJoinPoint joinPoint, OperationLog opLog) throws Throwable {
        Object result = null;
        Throwable failure = null;
        try {
            result = joinPoint.proceed();
            return result;
        } catch (Throwable error) {
            failure = error;
            throw error;
        } finally {
            if (failure != null) {
                try {
                    recordFailedAttempt(opLog, joinPoint, result, failure);
                } catch (Exception e) {
                    log.warn("Failed to record platform audit attempt for {}: {}",
                        opLog.action(), e.getMessage());
                }
            }
        }
    }

    /**
     * 记录失败尝试：仅平台身份的调用产生平台审计
     */
    private void recordFailedAttempt(OperationLog opLog, ProceedingJoinPoint joinPoint, Object result, Throwable failure) {
        var identity = AccessRequestContext.get();
        if (identity == null || identity.callerType() != CallerType.PLATFORM) {
            return;
        }
        EvaluationContext context = buildEvaluationContext(joinPoint, result);
        String targetType = resolveTargetType(opLog.targetType(), context);
        String targetId = truncate(parseSpelOrDefault(opLog.targetId(), context, ""), TARGET_ID_MAX_LEN);
        Long targetTenant = null;
        if ("sys_tenant".equals(targetType) && targetId.matches("[1-9][0-9]*")) {
            targetTenant = Long.valueOf(targetId);
        }
        var request = HttpRequestUtils.currentRequest();
        Object actor = request == null ? null : request.getAttribute(PlatformActor.class.getName());
        var platformActor = actor instanceof PlatformActor verified ? verified
            : new PlatformActor(identity.operatorId(), null);
        boolean unknown = failure instanceof TenantGateUnavailableException;
        platformAudit.recordAttempt(platformActor, targetTenant, targetType, targetId, opLog.action(),
            unknown ? "PENDING" : "FAILURE",
            "操作" + (unknown ? "结果未确认" : "失败") + "(code=" + responseCode(result, failure) + ")");
    }

    /** 与公开信封 code 同口径；不把业务异常的 HTTP 200 误记为操作成功。 */
    private static int responseCode(Object result, Throwable failure) {
        if (failure instanceof BizException e) return e.getErrorCode();
        if (failure instanceof SystemException e) return e.getErrorCode();
        if (failure instanceof TenantGateUnavailableException) return 11113;
        if (failure instanceof TenantAccessDeniedException e) return e.code();
        if (failure instanceof SecurityException) return 403;
        if (failure instanceof cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException) return 90001;
        if (failure instanceof cn.ac.fage.accessmesh.access.engine.kernel.AdmissionConfigurationException) return 20071;
        if (failure instanceof IllegalArgumentException) return 400;
        if (failure != null) return 99999;
        return result instanceof cn.ac.fage.accessmesh.common.model.R<?> response ? response.getCode() : 200;
    }

    /**
     * 按列上限截断字符串；null 或未超长原样返回。
     */
    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }

    /**
     * 构建 SpEL 求值上下文，包含方法参数和返回值
     */
    private EvaluationContext buildEvaluationContext(ProceedingJoinPoint joinPoint, Object result) {
        StandardEvaluationContext ctx = new StandardEvaluationContext();
        try {
            MethodSignature signature = (MethodSignature) joinPoint.getSignature();
            Method method = signature.getMethod();
            String[] paramNames = parameterNameDiscoverer.getParameterNames(method);
            Object[] args = joinPoint.getArgs();

            if (paramNames != null) {
                for (int i = 0; i < paramNames.length && i < args.length; i++) {
                    ctx.setVariable(paramNames[i], args[i]);
                }
            }
            ctx.setVariable("result", result);
        } catch (Exception e) {
            log.debug("Failed to build evaluation context: {}", e.getMessage());
        }
        return ctx;
    }

    /**
     * 解析 targetType：契约为固定小写物理表名，恒为字面量，不含 SpEL 变量引用。直接按字面量返回，
     * 仅在包含 SpEL 信号（{@code #} 变量 / {@code $} 占位符 / {@code T(} 类型引用）时走
     * {@link #parseSpelOrDefault}——避免对纯表名做无效 SpEL 解析（每次触发异常再回退）。
     */
    private String resolveTargetType(String targetType, EvaluationContext ctx) {
        if (targetType == null || isSpelLike(targetType)) {
            return parseSpelOrDefault(targetType, ctx, targetType);
        }
        return targetType;
    }

    /** 判定字符串是否形如 SpEL 表达式（含变量 `#`、占位符 `${`、类型引用 `T(`）。 */
    private static boolean isSpelLike(String s) {
        return s.contains("#") || s.contains("${") || s.contains("T(");
    }

    /**
     * 解析 SpEL 表达式，失败时返回默认值
     */
    private String parseSpelOrDefault(String spel, EvaluationContext context, String defaultValue) {
        if (spel == null || spel.isBlank()) {
            return defaultValue;
        }
        try {
            Expression expression = parser.parseExpression(spel);
            Object value = expression.getValue(context);
            return value != null ? value.toString() : defaultValue;
        } catch (Exception e) {
            log.debug("Failed to evaluate SpEL expression '{}': {}", spel, e.getMessage());
            return defaultValue;
        }
    }

}
