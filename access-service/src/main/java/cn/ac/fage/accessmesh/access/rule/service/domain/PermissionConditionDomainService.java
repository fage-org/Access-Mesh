package cn.ac.fage.accessmesh.access.rule.service.domain;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;

import java.util.List;
import java.util.Set;

/**
 * 权限条件领域服务接口（T-ACCESS-175）
 * <p>
 * 权限条件是 CEL 表达式（结果类型 bool）：公共条件模板存 {@code permission_condition}，
 * 授权页内联条件随授权行存 {@code role_resource_permission.inline_condition}；两者经同一共享运行时
 * 编译、规范化与求值。本服务提供表达式编译入口、请求级批量求值器与授权链路的条件直读。
 * </p>
 */
public interface PermissionConditionDomainService {

    /**
     * 条件缓存值：可用公共条件的表达式及其可下发属性（仅 enabled 且编译成功的条件入缓存）。
     *
     * @param expression      规范化 CEL 表达式
     * @param gatewayEvaluable 是否仅引用 request.*
     */
    record ConditionRule(String expression, boolean gatewayEvaluable) {
    }

    /**
     * 编译条件表达式：校验（长度/复杂度/返回类型/未声明变量）、规范化并做静态变量分析。
     * 管理页条件、授权行内联条件与实时校验接口共用同一入口；落库的是 {@code normalizedExpression()}。
     *
     * @param expression 表达式原文
     * @return 编译结果（规范化文本、哈希、可下发属性、引用变量）
     * @throws cn.ac.fage.accessmesh.common.exception.BizException 表达式未通过校验（20031）
     */
    CompiledCelCondition compileExpression(String expression);

    /**
     * 创建请求级批量条件评估器（T-PERM-061 A+ 形态：公共条件快照 = 请求级增量、四态建模）。
     * <p>
     * 批量判定路径消费——per-request 实例经方法参数传递，各段（scopeAll / 实例 / 父判定）
     * 共用同一快照；仅可用条件入 CONDITION_RULES 正缓存，失败态评估 fail-close。
     * 增量装载与次数口径见 {@link BatchConditionEvaluator}。
     * </p>
     *
     * @param tenantId 租户ID
     * @return 请求级批量条件评估器
     */
    BatchConditionEvaluator openBatchEvaluator(Long tenantId);

    /**
     * 按 ID 集合批量查有效条件行（Q-009 收敛读，T-ACCESS-044：无缓存直读、REQUIRED 跟随调用方）。
     * <p>
     * grant 授权链路消费（prevalidate 存量行快照装载）。禁接 CONDITION_RULES 缓存
     * （该轨带 enabled 过滤 + 缓存旧值，语义不符）。
     * </p>
     *
     * @param tenantId 租户ID
     * @param ids      条件ID集合
     * @return 有效条件行列表
     */
    List<PermissionCondition> selectValidConditionsByIds(Long tenantId, Set<Long> ids);

    /**
     * 按 code 集合批量查有效条件行（Q-009 收敛读；授权页按 conditionCode 引用公共条件）。
     *
     * @param tenantId 租户ID
     * @param codes    条件 code 集合
     * @return 有效条件行列表
     */
    List<PermissionCondition> selectValidConditionsByCodes(Long tenantId, Set<String> codes);
}
