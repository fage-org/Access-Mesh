package cn.ac.fage.accessmesh.access.rule.controller;

import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCheckReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionCreateReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionDetailReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionListReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionRemoveReq;
import cn.ac.fage.accessmesh.access.rule.dto.req.ConditionUpdateReq;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionCheckResp;
import cn.ac.fage.accessmesh.access.rule.dto.resp.ConditionResp;
import cn.ac.fage.accessmesh.access.rule.service.ConditionAppService;
import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.perm.common.dto.resp.ItemsResp;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 权限条件管理控制器
 * <p>
 * 提供公共条件模板的CRUD、查询与表达式实时校验。权限条件是 CEL 表达式（T-ACCESS-175），
 * 用于定义权限的生效条件（工作时间、来源网段、主体或资源属性等）；
 * 授权页内联条件随授权行走 apply-grant-plan，不在本控制器。
 * 所有接口采用POST + JSON Body方式。
 * </p>
 */
@RestController
@RequestMapping("/api/access/permission-condition")
public class ConditionController {

    private final ConditionAppService conditionAppService;

    /**
     * 构造函数注入依赖
     *
     * @param conditionAppService 条件管理服务
     */
    public ConditionController(ConditionAppService conditionAppService) {
        this.conditionAppService = conditionAppService;
    }

    /**
     * 创建权限条件
     * <p>
     * 创建新的公共条件模板。表达式经服务端编译、规范化后落库；未通过返回 20031。
     * </p>
     *
     * @param req 条件创建请求，包含编码、名称、CEL 表达式
     * @return 创建成功的条件详情
     */
    @PostMapping("/create")
    public R<ConditionResp> createCondition(@Valid @RequestBody ConditionCreateReq req) {
        return R.ok(conditionAppService.createCondition(TenantContextHolder.getTenantId(), req, null));
    }

    /**
     * 获取权限条件详情
     * <p>
     * 根据条件编码（业务键，T-PERM-029 从内部主键切换）查询条件的完整信息。
     * 读取无门禁（条件规则全租户开放、非敏感）。条件不存在抛 20006。
     * </p>
     *
     * @param req 详情请求，包含条件编码
     * @return 条件详情信息
     */
    @PostMapping("/detail")
    public R<ConditionResp> getCondition(@Valid @RequestBody ConditionDetailReq req) {
        return R.ok(conditionAppService.getCondition(TenantContextHolder.getTenantId(), req.conditionCode()));
    }

    /**
     * 查询权限条件列表
     * <p>
     * 返回租户下的公共条件模板列表（全量不分页，T-PERM-029 定案）。读取无门禁。
     * </p>
     *
     * @param req 空请求体
     * @return 条件列表
     */
    @PostMapping("/list")
    public R<ItemsResp<ConditionResp>> listConditions(@Valid @RequestBody ConditionListReq req) {
        return R.ok(new ItemsResp<>(conditionAppService.listConditions(TenantContextHolder.getTenantId())));
    }

    /**
     * 条件表达式实时校验
     * <p>
     * 供编辑器高级模式调用：校验语法、返回类型与变量声明，给出规范化文本与可下发属性；不落库。
     * 未通过不报错，结论在响应体里。
     * </p>
     *
     * @param req 待校验的表达式
     * @return 校验结果
     */
    @PostMapping("/check-expression")
    public R<ConditionCheckResp> checkExpression(@RequestBody ConditionCheckReq req) {
        return R.ok(conditionAppService.checkExpression(req == null ? null : req.expression()));
    }

    /**
     * 删除权限条件
     * <p>
     * 按条件编码集合（业务键，T-PERM-029 从内部主键切换）批量软删除；
     * 请求中不存在的编码静默跳过。
     * </p>
     *
     * @param req 条件编码集合请求，包含待删除的条件编码列表
     * @return 操作成功结果
     */
    @PostMapping("/remove")
    public R<Void> deleteCondition(@Valid @RequestBody ConditionRemoveReq req) {
        conditionAppService.deleteConditionsByCodes(TenantContextHolder.getTenantId(), req.codes(), null);
        return R.ok();
    }

    /**
     * 更新权限条件信息
     * <p>
     * 更新条件的名称、表达式、启用状态等属性。
     * </p>
     *
     * @param req 条件更新请求，以业务键 code 定位，包含要更新的属性值
     * @return 更新后的条件详情
     */
    @PostMapping("/update")
    public R<ConditionResp> updateCondition(@Valid @RequestBody ConditionUpdateReq req) {
        return R.ok(conditionAppService.updateCondition(TenantContextHolder.getTenantId(), req, null));
    }
}
