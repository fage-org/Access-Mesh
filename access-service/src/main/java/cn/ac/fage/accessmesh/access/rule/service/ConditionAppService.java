package cn.ac.fage.accessmesh.access.rule.service;

import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCreateReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionCheckResp;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionResp;

import java.util.List;

/**
 * 权限条件管理服务接口
 * <p>
 * 提供公共条件模板的CRUD操作与表达式实时校验。权限条件是 CEL 表达式，用于限定权限的生效条件
 * （工作时间、来源网段、主体或资源属性等）。管理端点定位一律使用业务键 code（uk tenant+code，
 * T-PERM-029 从内部主键切换）；内部主键 id 仅在授权链路（role_resource_permission.condition_id）中引用。
 * 授权页内联条件随授权行走（apply-grant-plan），不在本入口管理（T-ACCESS-175）。
 * </p>
 */
public interface ConditionAppService {

    /**
     * 创建权限条件
     * <p>
     * 创建新的公共条件模板：表达式经编译、规范化后落库，可下发属性由服务端静态分析得出。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        条件创建请求
     * @param operatorId 操作者ID
     * @return 创建的条件详情
     */
    ConditionResp createCondition(Long tenantId, ConditionCreateReq req, Long operatorId);

    /**
     * 获取权限条件详情
     * <p>
     * 根据条件编码查询权限条件详情。
     * </p>
     *
     * @param tenantId       租户ID
     * @param conditionCode  条件编码（业务键）
     * @return 条件详情
     * @throws cn.ac.fage.accessmesh.common.exception.BizException 条件不存在（20006）
     */
    ConditionResp getCondition(Long tenantId, String conditionCode);

    /**
     * 更新权限条件
     * <p>
     * 以业务键 code 定位并更新权限条件的基本信息和表达式（code 本身不可更新）。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        条件更新请求
     * @param operatorId 操作者ID
     * @return 更新后的条件详情
     */
    ConditionResp updateCondition(Long tenantId, ConditionUpdateReq req, Long operatorId);

    /**
     * 查询权限条件列表
     * <p>
     * 获取租户的全部公共条件模板（条件数量有界，全量返回不分页，与 service-config 同款定案）。
     * </p>
     *
     * @param tenantId 租户ID
     * @return 条件列表
     */
    List<ConditionResp> listConditions(Long tenantId);

    /**
     * 按业务键批量删除权限条件
     * <p>
     * 按条件编码集合批量软删除权限条件；请求中不存在的编码静默跳过（幂等语义）。
     * </p>
     *
     * @param tenantId   租户ID
     * @param codes      条件编码列表
     * @param operatorId 操作者ID
     */
    void deleteConditionsByCodes(Long tenantId, List<String> codes, Long operatorId);

    /**
     * 条件表达式实时校验（编辑器高级模式）：编译 + 规范化 + 可下发属性判定，不落库。
     * 未通过不抛业务异常，结论在响应里给出（输入过程中会反复调用）。
     *
     * @param expression 表达式原文
     * @return 校验结果
     */
    ConditionCheckResp checkExpression(String expression);
}
