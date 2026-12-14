package cn.ac.fage.accessmesh.access.engine.controller;

import cn.ac.fage.accessmesh.common.model.R;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.perm.common.dto.req.AuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.BatchAuthCheckReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.QueryResourcesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.QueryScopesReq;
import cn.ac.fage.accessmesh.access.engine.dto.AuthCheckResp;
import cn.ac.fage.accessmesh.access.engine.dto.BatchAuthCheckResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryResourcesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryScopesResp;
import cn.ac.fage.accessmesh.access.engine.service.PermissionAdmissionAppService;
import cn.ac.fage.accessmesh.access.engine.service.PermissionCheckAppService;
import cn.ac.fage.accessmesh.access.engine.service.PermissionQueryAppService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 权限校验控制器
 * <p>
 * 提供权限校验、资源查询等核心功能。
 * 该控制器是Gateway和SDK的主要调用入口，用于实时权限判定。
 * 所有接口采用POST + JSON Body方式。
 * 租户ID通过TenantContextHolder从X-Tenant-Id请求头获取。
 * </p>
 */
@RestController
@RequestMapping("/api/access/auth")
public class PermAuthController {

    private final PermissionCheckAppService permissionCheckAppService;
    private final PermissionQueryAppService permissionQueryAppService;
    private final PermissionAdmissionAppService permissionAdmissionAppService;

    /**
     * 构造函数注入依赖
     *
     * @param permissionCheckAppService 权限检查服务
     * @param permissionQueryAppService 权限查询服务
     * @param permissionAdmissionAppService 操作准入服务（T-ACCESS-059）
     */
    public PermAuthController(PermissionCheckAppService permissionCheckAppService,
                          PermissionQueryAppService permissionQueryAppService,
                          PermissionAdmissionAppService permissionAdmissionAppService) {
        this.permissionCheckAppService = permissionCheckAppService;
        this.permissionQueryAppService = permissionQueryAppService;
        this.permissionAdmissionAppService = permissionAdmissionAppService;
    }

    /**
     * 单次权限校验
     *
     * @param req 权限校验请求，包含用户ID、资源类型、资源编码、操作码
     * @return 权限校验结果，包含是否允许、拒绝原因等
     */
    @PostMapping("/check")
    public R<AuthCheckResp> check(@Valid @RequestBody AuthCheckReq req) {
        return R.ok(permissionCheckAppService.check(TenantContextHolder.getTenantId(), req));
    }

    /**
     * 批量权限校验
     *
     * @param req 批量权限校验请求，包含多个校验项
     * @return 批量校验结果，包含每个资源的校验状态
     */
    @PostMapping("/batch-check")
    public R<BatchAuthCheckResp> batchCheck(@Valid @RequestBody BatchAuthCheckReq req) {
        return R.ok(permissionCheckAppService.batchCheck(TenantContextHolder.getTenantId(), req));
    }


    /**
     * 查询用户可访问资源
     *
     * @param req 资源查询请求，包含用户ID、资源类型、操作码
     * @return 用户可访问的资源列表
     */
    @PostMapping("/query-resources")
    public R<QueryResourcesResp> queryResources(@Valid @RequestBody QueryResourcesReq req) {
        return R.ok(permissionQueryAppService.queryResources(TenantContextHolder.getTenantId(), req));
    }

    /**
     * 查询用户数据范围
     *
     * @param req 数据范围查询请求，包含用户ID、资源类型、资源编码
     * @return 用户的数据范围条件列表
     */
    @PostMapping("/query-scopes")
    public R<QueryScopesResp> queryScopes(@Valid @RequestBody QueryScopesReq req) {
        return R.ok(permissionQueryAppService.queryScopes(TenantContextHolder.getTenantId(), req));
    }


    /**
     * 在线操作准入判定（T-ACCESS-059，契约总册 §25.2）。
     * <p>
     * M2M 端点（网关回源／灰度强制在线）：路由匹配从该服务完整启用路由集取全部命中，
     * 同要求去重后经引擎 ADMISSION_CANDIDATES 评估；恒要求业务最终检查。
     * </p>
     */
    @PostMapping("/interface-admission")
    public R<InterfaceAdmissionResp> interfaceAdmission(@Valid @RequestBody InterfaceAdmissionReq req) {
        return R.ok(permissionAdmissionAppService.interfaceAdmission(TenantContextHolder.getTenantId(), req));
    }

    /**
     * 操作准入路由表快照（T-ACCESS-181，契约总册 §25.2）。
     * <p>
     * M2M 端点（网关本地判定）：该服务完整启用路由与各自准入要求＋配置代次（构建期自一致校验），
     * 与主体无关、同服务所有用户共享；schema 版本化。
     * </p>
     */
    @PostMapping("/interface-admission-routes")
    public R<InterfaceAdmissionRoutesResp> interfaceAdmissionRoutes(@Valid @RequestBody InterfaceAdmissionRoutesReq req) {
        return R.ok(permissionAdmissionAppService.interfaceAdmissionRoutes(TenantContextHolder.getTenantId(), req));
    }

    /**
     * 操作准入候选快照（T-ACCESS-181，契约总册 §25.2）。
     * <p>
     * M2M 端点（网关本地判定）：该主体在该服务命中的候选分支投影（按主体归并）＋部署级条件时区；
     * schema 版本化，与路由表快照同版本。
     * </p>
     */
    @PostMapping("/interface-admission-candidates")
    public R<InterfaceAdmissionCandidatesResp> interfaceAdmissionCandidates(
            @Valid @RequestBody InterfaceAdmissionCandidatesReq req) {
        return R.ok(permissionAdmissionAppService.interfaceAdmissionCandidates(TenantContextHolder.getTenantId(), req));
    }

}
