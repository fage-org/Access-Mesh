package cn.ac.fage.accessmesh.access.type.controller;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeysReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationCreateReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.OperationListReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.ItemsResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationImplicationResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationPermissionResp;
import cn.ac.fage.accessmesh.access.type.service.OperationAppService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 操作权限管理控制器
 * <p>
 * 提供操作权限的CRUD操作、查询功能和操作蕴含边的增删查。
 * 操作权限定义了可执行的动作类型，如查看、编辑、删除等；
 * 操作之间的覆盖关系由蕴含边表达（T-ACCESS-172）。
 * 所有接口采用POST + JSON Body方式。
 * </p>
 */
@RestController
@RequestMapping("/api/access/operation-permission")
public class OperationController {

    private final OperationAppService operationAppService;

    /**
     * 构造函数注入依赖
     *
     * @param operationAppService 操作权限管理服务
     */
    public OperationController(OperationAppService operationAppService) {
        this.operationAppService = operationAppService;
    }

    /**
     * 创建操作权限
     * <p>
     * 创建新的操作权限定义，如查看(VIEW)、导出(EXPORT)等。需指定资源类型、操作编码与名称；
     * 新建操作默认无覆盖出边，覆盖关系经蕴含边接口配置。
     * </p>
     *
     * @param req 操作创建请求，包含资源类型编码、操作编码、名称
     * @return 创建成功的操作权限详情
     */
    @PostMapping("/create")
    public R<OperationPermissionResp> createOperation(@Valid @RequestBody OperationCreateReq req) {
        return R.ok(operationAppService.createOperation(
                TenantContextHolder.getTenantId(), req.resourceTypeCode(), req.code(), req.name(), null));
    }

    /**
     * 获取操作权限详情
     * <p>
     * 以业务键 (resourceTypeCode, code) 查询操作的完整信息（T-PERM-028；
     * 全局操作概念已退役，resourceTypeCode 必填）。
     * </p>
     *
     * @param req 操作业务键请求
     * @return 操作权限详情信息
     */
    @PostMapping("/detail")
    public R<OperationPermissionResp> getOperation(@Valid @RequestBody OperationKeyReq req) {
        return R.ok(operationAppService.getOperation(TenantContextHolder.getTenantId(), req));
    }

    /**
     * 查询操作权限列表
     * <p>
     * 返回指定资源类型下的操作权限列表（类型不存在时返回空）。
     * 可用于前端权限配置选择。
     * </p>
     *
     * @param req 操作列表查询请求，包含资源类型编码过滤条件
     * @return 操作权限列表
     */
    @PostMapping("/list")
    public R<ItemsResp<OperationPermissionResp>> listOperations(@Valid @RequestBody OperationListReq req) {
        return R.ok(new ItemsResp<>(
            operationAppService.listOperations(TenantContextHolder.getTenantId(), req.resourceTypeCode())
        ));
    }

    /**
     * 更新操作权限信息
     * <p>
     * 以业务键定位后更新操作的名称等属性（编码为业务键不可更新；覆盖关系经蕴含边接口维护）。
     * </p>
     *
     * @param req 操作更新请求，包含业务键和新属性值
     * @return 更新后的操作权限详情
     */
    @PostMapping("/update")
    public R<OperationPermissionResp> updateOperation(@Valid @RequestBody OperationUpdateReq req) {
        return R.ok(operationAppService.updateOperation(TenantContextHolder.getTenantId(), req, null));
    }

    /**
     * 删除操作权限
     * <p>
     * 以业务键批量软删除操作权限，会同时处理操作权限关联的数据。
     * </p>
     *
     * @param req 业务键集合请求，包含待删除的操作权限业务键列表
     * @return 操作成功结果
     */
    @PostMapping("/remove")
    public R<Void> deleteOperation(@Valid @RequestBody OperationKeysReq req) {
        operationAppService.deleteOperations(TenantContextHolder.getTenantId(), req.items(), null);
        return R.ok();
    }

    /**
     * 新增操作蕴含边
     * <p>
     * parentOperationCode 指向的操作覆盖 impliedOperationCode 指向的操作；两端须属同一资源类型，
     * 成环（含有向环、自环与双向互相覆盖）时拒绝。
     * </p>
     *
     * @param req 蕴含边请求（资源类型编码 + 两端操作编码）
     * @return 落库后的蕴含边
     */
    @PostMapping("/implication/add")
    public R<OperationImplicationResp> addImplication(@Valid @RequestBody OperationImplicationReq req) {
        return R.ok(operationAppService.addImplication(TenantContextHolder.getTenantId(), req, null));
    }

    /**
     * 移除操作蕴含边
     *
     * @param req 蕴含边请求（资源类型编码 + 两端操作编码）
     * @return 操作成功结果
     */
    @PostMapping("/implication/remove")
    public R<Void> removeImplication(@Valid @RequestBody OperationImplicationReq req) {
        operationAppService.removeImplication(TenantContextHolder.getTenantId(), req, null);
        return R.ok();
    }

    /**
     * 查询操作蕴含边列表
     *
     * @param req 操作列表查询请求，resourceTypeCode 可选过滤
     * @return 蕴含边列表
     */
    @PostMapping("/implication/list")
    public R<ItemsResp<OperationImplicationResp>> listImplications(@Valid @RequestBody OperationListReq req) {
        return R.ok(new ItemsResp<>(
            operationAppService.listImplications(TenantContextHolder.getTenantId(), req.resourceTypeCode())
        ));
    }
}
