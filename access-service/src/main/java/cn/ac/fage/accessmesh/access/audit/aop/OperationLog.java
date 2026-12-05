package cn.ac.fage.accessmesh.access.audit.aop;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 平台写操作审计标记。
 * <p>
 * 标注在平台运营的写方法上（租户开通/改名/启停、首管理员密码重置、平台账号管理与改密），
 * 由 {@link OperationLogAspect} 在主事务结束后拦截：方法抛出异常时，切面按本注解给出的
 * 动作与目标独立补记失败/结果未确认的平台审计。成功审计由业务事务内的
 * {@code PlatformAuditDomainService.record} 与业务变更同事务写入，切面不重复记录。
 * </p>
 * <p>
 * 租户侧入口级操作日志已随租户旧审计整体移除（T-ACCESS-164）：本注解只服务平台审计，
 * 不得标注在租户业务方法上。平台写入口的标注覆盖由
 * {@code AppServiceOperationLogCoverageTest} 守卫。
 * </p>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface OperationLog {

    /**
     * 操作动作（大写事件码，如 TENANT_CREATE），与同事务成功审计使用的动作一致。
     */
    String action();

    /**
     * 目标类型（小写物理表名，如 sys_tenant、platform_account、sys_user）。
     * {@code sys_tenant} 的目标 ID 会被解析为被操作租户，写入平台审计的目标租户列。
     */
    String targetType();

    /**
     * 目标ID（SpEL 表达式，引用方法参数，如 #req.code()、#accountId）
     */
    String targetId();
}
