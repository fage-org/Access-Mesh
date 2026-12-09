package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import cn.ac.fage.accessmesh.perm.common.dto.req.UserEffectivePermissionCodesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.UserEffectivePermissionCodesResp;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewResult;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.engine.service.PermissionViewAppService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.engine.util.PermViewAssembler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
public class PermissionViewAppServiceImpl implements PermissionViewAppService {

    private final TypeResolutionService typeResolutionService;
    private final ScopeAndResourceExecutor scopes;
    private final QueryGate queryGate;
    private final PermViewAssembler permViewAssembler;

    public PermissionViewAppServiceImpl(TypeResolutionService typeResolutionService,
                                         ScopeAndResourceExecutor scopes,
                                         QueryGate queryGate,
                                         PermViewAssembler permViewAssembler) {
        this.typeResolutionService = typeResolutionService;
        this.scopes = scopes;
        this.queryGate = queryGate;
        this.permViewAssembler = permViewAssembler;
    }

    /**
     * 用户有效权限码聚合查询（v1.4 双轨并行 / 命名空间统一）。
     * <p>
     * 实现路径：解析 userId 并门禁 USER:VIEW → 评估后的完整授权清单＋有效操作投影
     * → 用 {@link PermViewAssembler#assemble} 应用资源类型
     * 白名单 + 排除 API + 不分页 → 遍历引擎有效操作投影，拼成
     * {@code "<resourceTypeCode>:<operationCode>"}，写入 LinkedHashSet 去重。
     * <p>
     * 不分页 / 不截断：所有 entries 全量遍历，确保任何用户的所有有效权限码均被返回。
     */
    @Override
    public UserEffectivePermissionCodesResp getEffectivePermissionCodesForManage(Long tenantId, UserEffectivePermissionCodesReq req) {
        Long operatorId = OperatorContext.getOperatorId();

        // 解析目标用户
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) {
            return new UserEffectivePermissionCodesResp(List.of());
        }

        // 门禁：自查豁免；查他人时操作者需对被查用户有 USER:VIEW，防任意登录用户枚举 ID 越权读取他人权限码。
        // T-PERM-089：查看他人门禁走 QueryGate（判定面门面）。
        if (!Objects.equals(operatorId, userId)
            && !queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.USER, String.valueOf(userId), OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on USER:" + userId);
        }
        return getEffectivePermissionCodes(tenantId, req);
    }

    @Override
    public UserEffectivePermissionCodesResp getEffectivePermissionCodes(Long tenantId, UserEffectivePermissionCodesReq req) {
        PermViewResult viewResult = buildEffectiveView(tenantId, req, PresentationExpansion.NONE);
        if (viewResult == null) {
            return new UserEffectivePermissionCodesResp(List.of());
        }

        // 从有效操作投影全量提取 resourceTypeCode:operationCode；类型码取引擎本次执行已解析的映射
        // （resourceTypeCodeMap 是 resourceId -> typeCode，实例级 view 用，不适用本接口）
        Map<Integer, String> typeCodeMap = viewResult.getResourceTypeCodes();

        // 权限码全量聚合（不分页不截断）：有效操作投影含操作覆盖展开（UPDATE 覆盖 VIEW 等，
        // 方向优先口径——derivation 不作筛选条件，覆盖行与原授行都在投影内，设计 §6.4）
        Set<String> permCodes = new LinkedHashSet<>();
        for (var entry : viewResult.getEffectiveOperationEntries()) {
            if (entry.resourceType() == null
                || entry.operationCode() == null) {
                continue;
            }
            String resourceTypeCode = typeCodeMap.get(entry.resourceType());
            if (resourceTypeCode == null) {
                continue;
            }
            permCodes.add(BusinessKeyUtil.permissionCode(resourceTypeCode, entry.operationCode()));
        }
        return new UserEffectivePermissionCodesResp(new ArrayList<>(permCodes));
    }

    @Override
    public EffectiveResourceAccess getEffectiveResourceAccess(Long tenantId, UserEffectivePermissionCodesReq req) {
        PermViewResult viewResult = buildEffectiveView(tenantId, req, PresentationExpansion.CHILDREN);
        if (viewResult == null) {
            return EffectiveResourceAccess.empty();
        }
        // 分类源=过滤后保留事实（GrantFact 显式 scopeAll/resourceEntityId，与旧 effective 条目
        // 同源等价）：scopeAll 条目 resourceEntityId 为 null（全范围授权），按资源类型收集；
        // 实例条目按类型分组（instanceIdsByType，不含子孙扩展）供 T-ACCESS-052 类型页菜单准入
        // 与目录实例过滤的「该类型有任一可见实例」判定
        Set<Integer> allScopeTypes = new LinkedHashSet<>();
        Set<Long> resourceEntityIds = new LinkedHashSet<>();
        Map<Integer, Set<Long>> instanceIdsByType = new LinkedHashMap<>();
        for (GrantFact entry : viewResult.getEntries()) {
            if (entry.resourceType() == null) {
                continue;
            }
            if (Boolean.TRUE.equals(entry.scopeAll())) {
                allScopeTypes.add(entry.resourceType());
            } else if (entry.resourceEntityId() != null) {
                resourceEntityIds.add(entry.resourceEntityId());
                instanceIdsByType.computeIfAbsent(entry.resourceType(), _unused -> new LinkedHashSet<>())
                    .add(entry.resourceEntityId());
            }
        }
        // 判定面继承（读过滤面默认开，Q12 矩阵；T-PERM-057 落位）：子孙扩展取引擎展示投影的
        // CHILD 展开行（一次合批，而非逐目标闭包）——授父分组 VIEW → 子报表/子菜单实例可见
        // （engine/implementation.md §3.4 读过滤面继承落位）
        for (PresentationEntry entry : viewResult.getPresentation()) {
            if (entry.derivation() == Derivation.CHILD && entry.displayedEntityId() != null) {
                resourceEntityIds.add(entry.displayedEntityId());
            }
        }
        return new EffectiveResourceAccess(allScopeTypes, resourceEntityIds, instanceIdsByType);
    }

    /**
     * 构建用户有效权限视图（getEffectivePermissionCodes 与 getEffectiveResourceAccess 的公共管线）。
     * <p>
     * 步骤：解析 userId → 评估后的完整授权清单（User 主体内部完成有效角色解析＋互斥双删）→
     * 装配器按资源类型白名单过滤（排除 API 资源、包含 scope 权限、不分页）。
     * 任一前置步骤失败返回 null（调用方按「无权限」处理）。
     * </p>
     * <p>
     * 本管线不设 {@code USER:VIEW} 门禁：调用方各自负责入口门禁——
     * permission 域独立 HTTP 入口走 {@link #getEffectivePermissionCodesForManage}
     * （自查豁免 + 查他人需 USER:VIEW）；query 包内部调用由其入口 Controller 门禁
     * （自查豁免 + {@code USER:VIEW}）兜底。
     * </p>
     */
    private PermViewResult buildEffectiveView(Long tenantId, UserEffectivePermissionCodesReq req,
                                             PresentationExpansion expansion) {
        // 1. 解析 userId
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) {
            return null;
        }

        // 2. 评估后的完整授权清单＋有效操作投影（条件与权限互斥都评估；clientIp 从当前请求装配，
        //    IP 类条件按真实请求 IP 评估而非 fail-closed 摘除（T-PERM-091 外评 P1 修复）；
        //    无角色/零授权行/评估清空统一映射 null——与旧 !allowed() 早退等价）。
        //    展示方向由调用方按需选择：权限码聚合不需要展开，资源可达集需要 CHILD 展开行做子孙扩展
        ResourceListResult result = scopes.listAccessibleResources(new ResourceListRequest(tenantId, new User(userId),
            CallerContext.ofCurrentRequest(), expansion));
        if (result.status() != CollectionStatus.PRESENT) {
            return null;
        }

        // 3. 通过装配器过滤（仅按资源类型白名单 + 排除 API）。分页键显式给 MAX_VALUE：
        //    PermViewAssembler.paginate「分页延迟到调用方聚合后执行」，assemble 总是返回全量
        //    已过滤 entries，此处天然不分页（权限码全量聚合，验收第 2 条）；不给 pageSize 会
        //    走 "<= 0 用默认 20" 分支。sourceRoles 不需要（权限码下发无需来源角色）
        PermViewFilter filter = new PermViewFilter();
        filter.setResourceTypes(req.resourceTypeCodes() == null ? null : new LinkedHashSet<>(req.resourceTypeCodes()));
        filter.setExcludeApiResources(true);
        filter.setIncludeScopePermissions(true);
        filter.setIncludeSourceRoles(false);
        filter.setSourceRoleLimit(0);
        filter.setPageNum(1);
        filter.setPageSize(Integer.MAX_VALUE);

        return permViewAssembler.assemble(tenantId, result, filter);
    }

}
