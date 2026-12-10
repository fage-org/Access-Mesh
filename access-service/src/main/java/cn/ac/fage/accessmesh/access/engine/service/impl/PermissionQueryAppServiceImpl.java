package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import cn.ac.fage.accessmesh.perm.common.dto.req.QueryResourcesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.QueryScopesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryResourcesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryScopesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.QueryScopesResp.ScopeGroup;
import cn.ac.fage.accessmesh.access.engine.service.PermissionQueryAppService;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.kernel.ByCode;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeRequest;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeResult.ScopeStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.ReadMode;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.ParentRequirement;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationExpansion;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 权限查询应用服务实现
 * <p>
 * 提供高级查询功能：资源查询、范围查询。
 * 两个入口都交给范围与资源执行器：queryResources=评估后的可访问资源清单（展示树扩展走
 * 展示投影，判定与展示分离）；queryScopes=主资源上下文下的数据范围（主资源权限判定与范围授权
 * 同源读取，四态分组由执行器投影，本类只做线格式组装）。
 * </p>
 */
@Service
public class PermissionQueryAppServiceImpl implements PermissionQueryAppService {

    /** 展示派生行的 grantSource（PARENT/CHILD 派生行克隆源事实并对外标 INHERITED）。 */
    private static final String GRANT_SOURCE_INHERITED = "INHERITED";

    private final TypeResolutionService typeResolutionService;
    private final DomainClassifyService domainClassifyService;
    private final ScopeAndResourceExecutor scopes;

    /**
     * 构造函数注入依赖
     *
     * @param typeResolutionService  类型解析服务（主体/父对象预检查与类型码解析）
     * @param domainClassifyService  域分类服务（queryResources 的 domainCode 过滤）
     * @param scopes                 范围与资源执行器
     */
    public PermissionQueryAppServiceImpl(TypeResolutionService typeResolutionService,
                                         DomainClassifyService domainClassifyService,
                                         ScopeAndResourceExecutor scopes) {
        this.typeResolutionService = typeResolutionService;
        this.domainClassifyService = domainClassifyService;
        this.scopes = scopes;
    }

    // ===== queryResources（评估后的可访问资源清单；展示面树扩展归展示投影） =====

    /**
     * 查询用户有权限的资源列表
     * <p>
     * 取用户评估后的完整授权清单（scopeAll 和实例级）；
     * includeChildren/includeInherited 树扩展经展示投影派生
     * （T-PERM-057 第三套形态收编口径延续：清单面树扩展归口展示面展开，
     * 判定与展示分离，契约字段语义不变）。
     * 返回用户可访问的资源列表与缓存有效期（T-PERM-018 后不再返回 permissionVersion）。
     * </p>
     *
     * @param tenantId 租户ID
     * @param req      资源查询请求
     * @return 资源查询响应，包含资源列表和缓存有效期
     */
    @Override
    @Transactional(readOnly = true)
    public QueryResourcesResp queryResources(Long tenantId, QueryResourcesReq req) {
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) return new QueryResourcesResp(List.of(), 60);

        PresentationExpansion expansion = presentationExpansion(req.includeChildren(), req.includeInherited());
        ResourceListResult result = scopes.listAccessibleResources(new ResourceListRequest(tenantId, new User(userId),
            CallerContext.fromCallerMap(req.context()), expansion));
        return buildQueryResourcesResponse(result, req, tenantId);
    }

    /** 展示展开方向：includeChildren→CHILDREN、includeInherited→PARENTS、两者→BOTH（判定不受影响）。 */
    private static PresentationExpansion presentationExpansion(Boolean includeChildren, Boolean includeInherited) {
        boolean children = Boolean.TRUE.equals(includeChildren);
        boolean parents = Boolean.TRUE.equals(includeInherited);
        if (children && parents) return PresentationExpansion.BOTH;
        if (children) return PresentationExpansion.CHILDREN;
        if (parents) return PresentationExpansion.PARENTS;
        return PresentationExpansion.NONE;
    }

    /**
     * 响应组装（消费清单结果：保留事实＋展示投影＋描述块）。
     * <p>
     * 展开行=PresentationEntry 按源授权关联（PARENT/CHILD 派生行 grantSource=INHERITED，
     * 克隆口径沿统一引擎前的清单实现）；T-PERM-058：子权限行不进清单面——其授权只在
     * query-scopes 主资源上下文内生效/可见，独立 INSTANCE 条目呈现会误导调用方。
     * </p>
     */
    private QueryResourcesResp buildQueryResourcesResponse(ResourceListResult result, QueryResourcesReq req, Long tenantId) {
        Set<String> resourceTypeCodes = new HashSet<>(req.resourceTypeCodes());
        Set<String> operationCodes = new HashSet<>(req.operationCodes());
        String codeType = req.codeType();
        String domainCode = req.domainCode();
        List<GrantFact> rows = responseRows(result);
        // T-PERM-058：depend_on 子行不进清单面（子行实例 ≠ 独立可访问）
        rows = rows.stream().filter(e -> e.dependOn() == null).toList();

        Map<Long, ResourceDescription> resMap = result.descriptions().resources();
        Map<Integer, OperationCatalog> catalogs = OperationCatalog.byType(result.descriptions().operations().values());

        // 资源类型码取引擎本次执行已解析的映射（查询侧走 TYPE_CODE 缓存的批量解析）
        Map<Integer, String> resourceTypeCodeMap = result.resourceTypeCodes();

        // 按操作码过滤
        // 先构建 (类型, 操作码)→操作定义 索引用于 opMatch
        Map<String, OperationDefinition> opByCode = result.descriptions().operations().values().stream()
            .collect(Collectors.toMap(
                o -> BusinessKeyUtil.operationCodeKey(o.resourceType(), o.code()),
                o -> o, (a, b) -> a));

        // 覆盖判定与引擎同口径：授权行操作的传递覆盖集合（蕴含边闭包）包含请求操作即命中
        java.util.function.Predicate<GrantFact> opMatch = entry -> {
            if (entry.operationPermissionId() == null || entry.resourceType() == null) return false;
            if (operationCodes.isEmpty()) return true;
            OperationCatalog catalog = catalogs.get(entry.resourceType());
            OperationDefinition granted = catalog == null ? null : catalog.operations().get(entry.operationPermissionId());
            if (granted == null) return false;
            // 检查授予的操作是否覆盖请求中的任一操作
            return operationCodes.stream().anyMatch(reqOp -> {
                OperationDefinition target = opByCode.get(
                    BusinessKeyUtil.operationCodeKey(entry.resourceType(), reqOp));
                return target != null && catalog.covers(granted.id(), target.id());
            });
        };

        // 按 domainCode 过滤
        // T-PERM-055/T-ACCESS-169：GLOBAL_PLUS 覆盖集一次预载，谓词内 contains 复用（避免逐条目点查放大）
        Set<String> domainCoveredTypeCodes = domainCode == null || domainCode.isBlank()
            ? null
            : domainClassifyService.preloadCoveredTypeCodes(tenantId, DomainQueryMode.GLOBAL_PLUS, domainCode);
        java.util.function.Predicate<GrantFact> domainMatch = entry -> {
            if (domainCoveredTypeCodes == null) return true;
            if (entry.resourceType() == null) return false;
            String rtCode = resourceTypeCodeMap.get(entry.resourceType());
            return rtCode != null && domainCoveredTypeCodes.contains(rtCode);
        };

        // 按 codeType 过滤
        java.util.function.Predicate<GrantFact> codeTypeMatch = entry -> {
            if (codeType == null || codeType.isBlank()) return true;
            if (entry.resourceEntityId() == null) return true; // scopeAll 不限 codeType
            ResourceDescription res = resMap.get(entry.resourceEntityId());
            return res == null || res.codeType() == null
                || codeType.equalsIgnoreCase(res.codeType());
        };

        List<QueryResourcesResp.ResourceEntry> entries = new ArrayList<>();

        // 1. scopeAll entries — filter by operationCodes, domainCode, codeType
        Map<Integer, List<GrantFact>> scopeAllByType = rows.stream()
            .filter(e -> Boolean.TRUE.equals(e.scopeAll()) && e.resourceEntityId() == null)
            .collect(Collectors.groupingBy(GrantFact::resourceType, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<Integer, List<GrantFact>> e : scopeAllByType.entrySet()) {
            String rtCode = resourceTypeCodeMap.get(e.getKey());
            if (rtCode == null || (!resourceTypeCodes.isEmpty() && !resourceTypeCodes.contains(rtCode))) {
                continue;
            }
            // 先按 operationCodes / domainCode / codeType 过滤条目
            List<GrantFact> matchedPerms = e.getValue().stream()
                .filter(opMatch).filter(domainMatch).filter(codeTypeMatch).toList();
            if (matchedPerms.isEmpty()) continue;

            Set<String> ops = matchedPerms.stream()
                .map(entry -> grantedOperationCode(catalogs, entry)).filter(Objects::nonNull)
                .filter(op -> operationCodes.isEmpty() || operationCodes.contains(op))
                .collect(Collectors.toCollection(LinkedHashSet::new));
            if (ops.isEmpty() && !operationCodes.isEmpty()) continue;

            List<String> sources = matchedPerms.stream().map(GrantFact::grantSource).filter(Objects::nonNull).distinct().toList();
            entries.add(new QueryResourcesResp.ResourceEntry(
                rtCode, null, null, null, false, ScopeMode.ALL,
                new ArrayList<>(ops), sources));
        }

        // 2. Instance-level entries — filter by resourceType, operationCodes, domainCode, codeType
        Map<Long, List<GrantFact>> byResource = rows.stream()
            .filter(e -> e.resourceEntityId() != null)
            .collect(Collectors.groupingBy(GrantFact::resourceEntityId, LinkedHashMap::new, Collectors.toList()));
        for (Map.Entry<Long, List<GrantFact>> e : byResource.entrySet()) {
            ResourceDescription res = resMap.get(e.getKey());
            if (res == null) continue;
            String rtCode = resourceTypeCodeMap.get(res.resourceType());
            if (rtCode == null || (!resourceTypeCodes.isEmpty() && !resourceTypeCodes.contains(rtCode))) {
                continue;
            }
            // 先按 operationCodes / domainCode / codeType 过滤条目
            List<GrantFact> matchedPerms = e.getValue().stream()
                .filter(opMatch).filter(domainMatch).filter(codeTypeMatch).toList();
            if (matchedPerms.isEmpty()) continue;

            Set<String> ops = matchedPerms.stream()
                .map(entry -> grantedOperationCode(catalogs, entry)).filter(Objects::nonNull)
                .filter(op -> operationCodes.isEmpty() || operationCodes.contains(op))
                .collect(Collectors.toCollection(LinkedHashSet::new));
            if (ops.isEmpty() && !operationCodes.isEmpty()) continue;

            List<String> sources = matchedPerms.stream().map(GrantFact::grantSource).filter(Objects::nonNull).distinct().toList();
            boolean canGrant = matchedPerms.stream().anyMatch(p -> Boolean.TRUE.equals(p.canGrant()));
            entries.add(new QueryResourcesResp.ResourceEntry(
                rtCode, res.code(), res.codeType(), res.name(),
                canGrant, ScopeMode.INSTANCE,
                new ArrayList<>(ops), sources));
        }

        return new QueryResourcesResp(entries, 60);
    }

    /** 授权行直接授予的操作码（不展开覆盖）；操作已不在目录时返回 null。 */
    private static String grantedOperationCode(Map<Integer, OperationCatalog> catalogs, GrantFact entry) {
        OperationCatalog catalog = entry.resourceType() == null ? null : catalogs.get(entry.resourceType());
        OperationDefinition granted = catalog == null || entry.operationPermissionId() == null
            ? null : catalog.operations().get(entry.operationPermissionId());
        return granted == null ? null : granted.code();
    }

    /**
     * 响应行集合＝对外清单行（保留事实＋展示派生行）。
     * <p>
     * 无展示展开：保留事实本身（grantSource 为存储值）；有展示展开：按
     * PresentationEntry 驱动——ORIGINAL 行取源事实，PARENT/CHILD 行以展示实体
     * 克隆源事实（grantSource=INHERITED，克隆口径沿统一引擎前的清单实现）。
     * </p>
     */
    private List<GrantFact> responseRows(ResourceListResult result) {
        List<GrantFact> kept = result.retained();
        List<PresentationEntry> presentation = result.presentation();
        if (presentation.isEmpty()) {
            return kept;
        }
        Map<Long, GrantFact> factsById = new LinkedHashMap<>();
        kept.forEach(f -> factsById.putIfAbsent(f.permissionId(), f));
        List<GrantFact> rows = new ArrayList<>(presentation.size());
        for (PresentationEntry entry : presentation) {
            GrantFact fact = factsById.get(entry.sourcePermissionId());
            if (fact == null) {
                continue;
            }
            if (entry.derivation() == PresentationEntry.Derivation.ORIGINAL) {
                rows.add(fact);
            } else {
                rows.add(new GrantFact(fact.permissionId(), fact.roleId(), fact.resourceType(),
                    entry.displayedEntityId(), fact.operationPermissionId(), fact.scopeAll(), fact.canGrant(),
                    fact.conditionId(), fact.hasCondition(), fact.dependOn(), GRANT_SOURCE_INHERITED,
                    fact.inlineCondition(), fact.inlineGatewayEvaluable()));
            }
        }
        return rows;
    }

    // ===== queryScopes（主资源上下文下的数据范围；父权限判定与范围授权同源读取） =====

    /**
     * 数据范围查询（T-PERM-057 第六套形态收编口径延续：评估全进引擎，AppService 只留四态线格式组装）。
     * <p>
     * 条件评估、条目互斥、depend_on 子权限过滤（主资源上下文一等入参）全部由范围与资源执行器
     * 执行并投影四态分组；本类只做线格式组装，不重跑判定。主资源权限判定与范围授权读取同一份
     * 数据（{@link ReadMode#CACHED_SNAPSHOT}，2026-12-09 拍板）：撤权经提交后的失效广播生效，
     * 广播丢失时存在最长一个快照 TTL（10s）的窗口——期间 query-scopes 仍返回范围，而
     * auth/check 已返回拒绝。父对象存在性由外层预检查返回 OBJECT_KEY_NOT_FOUND（设计 §6.2）；
     * 无角色/主资源权限判定未通过映射既有整体原因 NO_PERMISSION 与全 DENIED 分组形状；
     * matchedParentOperations 取执行器给出的父操作命中摘要（已执行父判定的结果，不重跑）。
     * </p>
     */
    @Override
    @Transactional(readOnly = true)
    public QueryScopesResp queryScopes(Long tenantId, QueryScopesReq req) {
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) {
            return new QueryScopesResp("USER_NOT_FOUND", List.of(), List.of(), 60);
        }

        Long parentResourceEntityId = typeResolutionService.resolveResourceId(
            tenantId, req.parentResourceTypeCode(), req.parentResourceCode(), req.parentCodeType(), req.domainCode());
        if (parentResourceEntityId == null) {
            return new QueryScopesResp("OBJECT_KEY_NOT_FOUND", List.of(), List.of(), 60);
        }

        // 退化元素归一（沿 T-PERM-089 适配层归一口径）：父操作集过滤 null 元素后为空＝
        // 主资源权限判定必不通过（PARENT_NO_PERMISSION 整表拒绝），不进引擎直接给全 DENIED
        Set<String> parentOperations = req.parentOperationCodes() == null ? Set.of()
            : Set.copyOf(req.parentOperationCodes().stream().filter(Objects::nonNull).collect(Collectors.toSet()));
        if (parentOperations.isEmpty()) {
            return new QueryScopesResp("NO_PERMISSION", List.of(), buildDeniedGroups(req), 60);
        }

        // 范围要求＝类型×操作全组合（保持请求序）；null/空白元素的组合不进引擎，直接给 DENIED 分组
        // （范围操作无法解析时执行器同样给出 DENIED，形状一致）
        List<TypeOperation> requirements = new ArrayList<>();
        List<TypeOperation> degeneratePairs = new ArrayList<>();
        for (String typeCode : req.scopeResourceTypeCodes()) {
            for (String opCode : req.scopeOperationCodes()) {
                if (typeCode == null || typeCode.isBlank() || opCode == null || opCode.isBlank()) {
                    degeneratePairs.add(new TypeOperation(typeCode, opCode));
                } else {
                    requirements.add(new TypeOperation(typeCode, opCode));
                }
            }
        }
        if (requirements.isEmpty()) {
            return new QueryScopesResp(null, List.of(), degeneratePairs.stream()
                .map(key -> new ScopeGroup(key.resourceTypeCode(), key.operationCode(), ScopeMode.DENIED, List.of()))
                .toList(), 60);
        }

        ParentRequirement parent = new ParentRequirement(req.parentResourceTypeCode(),
            new ByCode(req.parentResourceCode(), req.parentCodeType(), null), parentOperations);
        // 执行器要求范围要求互不重复：重复范围码去重后判定，线格式仍按请求的全组合逐项给出
        // （重复项给重复分组，沿旧实现；claude 外评 P2）
        ScopeResult result = scopes.queryScopes(new ScopeRequest(tenantId, new User(userId),
            CallerContext.fromCallerMap(req.context()), parent, new ArrayList<>(new LinkedHashSet<>(requirements)),
            ReadMode.CACHED_SNAPSHOT));

        if (result.status() != ScopeStatus.GRANTED) {
            // 仅「主资源权限判定未通过 / 无角色」整表拒绝；条件评估清空与 depend_on 清空
            // 不属此列——评估前事实仍可四态分态（有覆盖→EMPTY），勿压成 DENIED
            // （grok 外评 P1：评估摘光范围类型时整表拒绝会让业务方把 EMPTY 误当 403）
            List<ScopeGroup> deniedGroups = buildDeniedGroups(req);
            return new QueryScopesResp("NO_PERMISSION", List.of(), deniedGroups, 60);
        }

        List<ScopeGroup> scopeGroups = mergeDegenerateGroups(toWireGroups(result.groups()),
            degeneratePairs, req);

        // T-API-002：父权限 id 集合仅内部用于 DEPENDENT 子权限过滤，不再进线格式
        return new QueryScopesResp(
            null,
            new ArrayList<>(result.matchedParentOperations()),
            scopeGroups,
            60
        );
    }

    /** 引擎分组 → 线格式分组（四态枚举同源，字段平移，保持引擎给出的请求序）。 */
    private static List<ScopeGroup> toWireGroups(List<cn.ac.fage.accessmesh.access.engine.executor.ScopeGroup> groups) {
        return groups.stream().map(group -> new ScopeGroup(group.requirement().resourceTypeCode(),
            group.requirement().operationCode(), group.mode(),
            group.items().stream()
                .map(item -> new QueryScopesResp.ScopeItem(item.code(), item.codeType(), item.name())).toList())).toList();
    }

    /**
     * 构造全 DENIED 分组（父资源鉴权整体拒绝时使用）。
     */
    private List<ScopeGroup> buildDeniedGroups(QueryScopesReq req) {
        List<ScopeGroup> groups = new ArrayList<>();
        for (String scopeTypeCode : req.scopeResourceTypeCodes()) {
            for (String scopeOpCode : req.scopeOperationCodes()) {
                groups.add(new ScopeGroup(
                    scopeTypeCode, scopeOpCode, ScopeMode.DENIED,
                    List.of()
                ));
            }
        }
        return groups;
    }

    /**
     * 线格式分组按请求的类型×操作全组合逐项对齐：重复范围码给重复分组（执行器按去重后的要求判定），
     * 退化（null/空白元素）组合为 DENIED——旧引擎对这些组合解析必落空出 DENIED。
     */
    private static List<ScopeGroup> mergeDegenerateGroups(List<ScopeGroup> projected,
                                                          List<TypeOperation> degeneratePairs, QueryScopesReq req) {
        Map<TypeOperation, ScopeGroup> projectedByKey = new LinkedHashMap<>();
        projected.forEach(group -> projectedByKey.putIfAbsent(
            new TypeOperation(group.resourceTypeCode(), group.operationCode()), group));
        Set<TypeOperation> degenerate = new HashSet<>(degeneratePairs);
        List<ScopeGroup> merged = new ArrayList<>();
        for (String typeCode : req.scopeResourceTypeCodes()) {
            for (String opCode : req.scopeOperationCodes()) {
                TypeOperation key = new TypeOperation(typeCode, opCode);
                // 执行器对每个范围要求都给出分组；对不上分组时按 DENIED 给出，不让分组数少于请求数
                ScopeGroup group = degenerate.contains(key) || !projectedByKey.containsKey(key)
                    ? new ScopeGroup(typeCode, opCode, ScopeMode.DENIED, List.of()) : projectedByKey.get(key);
                merged.add(group);
            }
        }
        return merged;
    }

}
