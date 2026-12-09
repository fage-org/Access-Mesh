package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewResult;
import cn.ac.fage.accessmesh.access.engine.dto.PermViewResult.RoleInfo;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.RoleDescription;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationDefinition;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 权限视图装配器
 * <p>
 * 接收引擎的可访问资源清单结果（保留事实＋有效操作投影＋展示投影＋描述块）
 * ＋ {@link PermViewFilter}，应用过滤和分页逻辑，返回 {@link PermViewResult}。
 * 作为 Spring Bean 注入所需服务依赖。
 * </p>
 */
@Component
public class PermViewAssembler {

    private final TypeResolutionService typeResolutionService;
    private final DomainClassifyService domainClassifyService;
    private final BizDomainMapper bizDomainMapper;

    public PermViewAssembler(TypeResolutionService typeResolutionService,
                             DomainClassifyService domainClassifyService,
                             BizDomainMapper bizDomainMapper) {
        this.typeResolutionService = typeResolutionService;
        this.domainClassifyService = domainClassifyService;
        this.bizDomainMapper = bizDomainMapper;
    }

    /**
     * 将引擎事实结果转换为 {@link PermViewResult}，
     * 应用指定的过滤条件和分页参数。
     *
     * @param tenantId 租户ID
     * @param result   可访问资源清单结果（来自范围与资源执行器）
     * @param filter   视图过滤条件（可为 null，使用默认值）
     * @return 权限视图结果
     */
    public PermViewResult assemble(Long tenantId, ResourceListResult result, PermViewFilter filter) {
        List<GrantFact> entries = result.retained();
        List<EffectiveOperationEntry> effectiveOperationEntries = result.effectiveOperations();
        Map<Long, ResourceDescription> resourceMap = result.descriptions().resources();
        Map<Long, OperationDefinition> operationMap = result.descriptions().operations();
        Map<Long, RoleDescription> roleMap = result.descriptions().roles();

        if (filter == null) {
            filter = new PermViewFilter();
        }

        // 类型码取引擎本次执行已解析的映射（查询侧走 TYPE_CODE 缓存的批量解析，覆盖全部条目的类型）
        Map<Integer, String> resourceTypeCodeMap = result.resourceTypeCodes();

        // Filtering pipeline
        entries = filterByScopePermissions(entries, filter);
        entries = filterByOperationCodes(entries, filter, operationMap, effectiveOperationEntries);
        entries = filterByResourceTypes(entries, filter, resourceMap, resourceTypeCodeMap);
        entries = filterByKeyword(entries, filter, resourceMap);
        entries = filterExcludeApiResources(entries, filter, resourceMap, resourceTypeCodeMap);
        entries = filterByDomainCode(entries, filter, resourceMap, resourceTypeCodeMap, tenantId);
        effectiveOperationEntries = filterEffectiveOperationEntries(effectiveOperationEntries, entries, filter);
        List<PresentationEntry> presentation = filterPresentation(result.presentation(), entries);

        // Build resource type code map (resourceId -> resourceTypeCode)
        Map<Long, String> resTypeCodeMap = new LinkedHashMap<>();
        for (GrantFact e : entries) {
            if (e.resourceEntityId() != null) {
                ResourceDescription res = resourceMap.get(e.resourceEntityId());
                if (res != null && res.resourceType() != null) {
                    resTypeCodeMap.put(e.resourceEntityId(), resourceTypeCodeMap.get(res.resourceType()));
                }
            }
        }

        // Build domain code map and source role map
        Map<Long, String> domainCodeMap = buildDomainCodeMap(entries, resourceMap, resourceTypeCodeMap, tenantId);
        Map<Long, RoleInfo> sourceRoleMap = buildSourceRoleMap(entries, roleMap, filter, tenantId);

        // Paginate
        return paginate(entries, effectiveOperationEntries, filter, resourceMap, operationMap, roleMap,
            sourceRoleMap, resTypeCodeMap, domainCodeMap, presentation, result.resourceTypeCodes());
    }

    // ===== 过滤方法 =====

    private List<GrantFact> filterByScopePermissions(List<GrantFact> entries, PermViewFilter filter) {
        if (!filter.isIncludeScopePermissions()) {
            return entries.stream()
                .filter(e -> e.dependOn() == null)
                .collect(Collectors.toList());
        }
        return entries;
    }

    private List<GrantFact> filterByOperationCodes(List<GrantFact> entries, PermViewFilter filter,
                                                   Map<Long, OperationDefinition> operationMap,
                                                   List<EffectiveOperationEntry> effectiveOperationEntries) {
        if (filter.getOperationCodes() == null || filter.getOperationCodes().isEmpty()
            || (operationMap.isEmpty() && effectiveOperationEntries.isEmpty())) {
            return entries;
        }
        Set<String> codes = filter.getOperationCodes();
        if (!effectiveOperationEntries.isEmpty()) {
            Set<Long> matchedSourcePermissionIds = effectiveOperationEntries.stream()
                .filter(e -> e.operationCode() != null && codes.contains(e.operationCode()))
                .map(EffectiveOperationEntry::sourcePermissionId)
                .collect(Collectors.toSet());
            return entries.stream()
                .filter(e -> matchedSourcePermissionIds.contains(e.permissionId()))
                .collect(Collectors.toList());
        }
        return entries.stream()
            .filter(e -> {
                // 无有效操作投影时按授权行直接授予的操作码精确匹配（不展开覆盖）
                OperationDefinition granted = operationMap.get(e.operationPermissionId());
                return granted != null && granted.code() != null && codes.contains(granted.code());
            })
            .collect(Collectors.toList());
    }

    private List<EffectiveOperationEntry> filterEffectiveOperationEntries(
            List<EffectiveOperationEntry> effectiveOperationEntries,
            List<GrantFact> entries,
            PermViewFilter filter) {
        if (effectiveOperationEntries == null || effectiveOperationEntries.isEmpty()) {
            return List.of();
        }
        Set<Long> allowedSourcePermissionIds = entries.stream()
            .map(GrantFact::permissionId)
            .collect(Collectors.toSet());
        Set<String> operationCodes = filter.getOperationCodes();
        return effectiveOperationEntries.stream()
            .filter(e -> allowedSourcePermissionIds.contains(e.sourcePermissionId()))
            .filter(e -> operationCodes == null || operationCodes.isEmpty()
                || (e.operationCode() != null && operationCodes.contains(e.operationCode())))
            .collect(Collectors.toList());
    }

    /**
     * 展示投影与过滤后条目同源收敛：只保留源授权行仍在 {@code entries} 内的展示行，
     * 避免白名单外类型或被过滤条目（如 API 资源）的 CHILD 展开行泄漏到菜单派生等下游消费面。
     */
    private List<PresentationEntry> filterPresentation(List<PresentationEntry> presentation,
                                                       List<GrantFact> entries) {
        if (presentation == null || presentation.isEmpty() || entries.isEmpty()) {
            return List.of();
        }
        Set<Long> allowedSourcePermissionIds = entries.stream()
            .map(GrantFact::permissionId)
            .collect(Collectors.toSet());
        return presentation.stream()
            .filter(entry -> allowedSourcePermissionIds.contains(entry.sourcePermissionId()))
            .toList();
    }

    /**
     * 事实↔投影按源授权行主键关联（GrantFact.permissionId ↔ EffectiveOperationEntry.sourcePermissionId）。
     * displayedEntityId 是展示资源——展示展开（PARENT/CHILD）下不等于源授权资源，不作关联键
     * （设计 §6.4 方向优先：父/子投影行保留自身派生来源，不得被来源过滤丢弃）。
     */

    private List<GrantFact> filterByResourceTypes(List<GrantFact> entries, PermViewFilter filter,
                                                  Map<Long, ResourceDescription> resourceMap,
                                                  Map<Integer, String> resourceTypeCodeMap) {
        if (filter.getResourceTypes() == null || filter.getResourceTypes().isEmpty()) {
            return entries;
        }
        Set<String> typeCodes = filter.getResourceTypes();
        return entries.stream()
            .filter(e -> {
                if (e.resourceEntityId() == null) {
                    // scopeAll 条目：按 resourceType 参与过滤
                    if (e.resourceType() == null) return false;
                    String typeCode = resourceTypeCodeMap.get(e.resourceType());
                    return typeCode != null && typeCodes.contains(typeCode);
                }
                ResourceDescription res = resourceMap.get(e.resourceEntityId());
                if (res == null || res.resourceType() == null) {
                    return false;
                }
                String typeCode = resourceTypeCodeMap.get(res.resourceType());
                return typeCode != null && typeCodes.contains(typeCode);
            })
            .collect(Collectors.toList());
    }

    private List<GrantFact> filterByKeyword(List<GrantFact> entries, PermViewFilter filter,
                                            Map<Long, ResourceDescription> resourceMap) {
        if (filter.getResourceKeyword() == null || filter.getResourceKeyword().isBlank()) {
            return entries;
        }
        String keyword = filter.getResourceKeyword().toLowerCase();
        return entries.stream()
            .filter(e -> {
                if (e.resourceEntityId() == null) {
                    return false; // scopeAll 条目没有具体资源名，keyword 过滤时不匹配
                }
                ResourceDescription res = resourceMap.get(e.resourceEntityId());
                return res != null && res.name() != null
                    && res.name().toLowerCase().contains(keyword);
            })
            .collect(Collectors.toList());
    }

    private List<GrantFact> filterExcludeApiResources(List<GrantFact> entries, PermViewFilter filter,
                                                      Map<Long, ResourceDescription> resourceMap,
                                                      Map<Integer, String> resourceTypeCodeMap) {
        if (!filter.isExcludeApiResources()) {
            return entries;
        }
        return entries.stream()
            .filter(e -> {
                if (e.resourceEntityId() == null) {
                    return true;
                }
                ResourceDescription res = resourceMap.get(e.resourceEntityId());
                if (res == null || res.resourceType() == null) {
                    return true;
                }
                String typeCode = resourceTypeCodeMap.get(res.resourceType());
                return !cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode.API.equals(typeCode);
            })
            .collect(Collectors.toList());
    }

    private List<GrantFact> filterByDomainCode(List<GrantFact> entries, PermViewFilter filter,
                                               Map<Long, ResourceDescription> resourceMap,
                                               Map<Integer, String> resourceTypeCodeMap,
                                               Long tenantId) {
        if (filter.getDomainCode() == null || filter.getDomainCode().isBlank()) {
            return entries;
        }
        String domainCode = filter.getDomainCode();
        // T-PERM-055/T-ACCESS-169：GLOBAL_PLUS 覆盖集一次预载，循环内 contains 复用（避免逐条目点查放大）
        Set<String> coveredTypeCodes = domainClassifyService.preloadCoveredTypeCodes(
            tenantId, DomainQueryMode.GLOBAL_PLUS, domainCode);
        return entries.stream()
            .filter(e -> {
                if (e.resourceEntityId() == null) {
                    // scopeAll 条目：按 resourceType 反查域分类，参与域过滤
                    if (e.resourceType() == null) return false;
                    String typeCode = resourceTypeCodeMap.get(e.resourceType());
                    if (typeCode == null) return false;
                    return coveredTypeCodes.contains(typeCode);
                }
                ResourceDescription res = resourceMap.get(e.resourceEntityId());
                if (res == null || res.resourceType() == null) {
                    return false;
                }
                String typeCode = resourceTypeCodeMap.get(res.resourceType());
                if (typeCode == null) {
                    return false;
                }
                return coveredTypeCodes.contains(typeCode);
            })
            .collect(Collectors.toList());
    }

    // ===== 映射构建方法 =====

    private Map<Long, String> buildDomainCodeMap(List<GrantFact> entries,
                                                 Map<Long, ResourceDescription> resourceMap,
                                                 Map<Integer, String> resourceTypeCodeMap,
                                                 Long tenantId) {
        if (resourceMap.isEmpty() || resourceTypeCodeMap.isEmpty()) {
            return Map.of();
        }

        Set<Long> resourceIds = entries.stream()
            .map(GrantFact::resourceEntityId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        // T-PERM-060：distinct typeCode 一次批量反查（登录权限串热路径，
        // 逐类型点查按 distinct 类型数 ×3 放大，类型数无硬上限）
        Set<String> distinctTypeCodes = new LinkedHashSet<>();
        for (Long resId : resourceIds) {
            ResourceDescription res = resourceMap.get(resId);
            if (res == null || res.resourceType() == null) {
                continue;
            }
            String typeCode = resourceTypeCodeMap.get(res.resourceType());
            if (typeCode != null) {
                distinctTypeCodes.add(typeCode);
            }
        }
        Map<String, Long> domainIdByTypeCode = distinctTypeCodes.isEmpty()
            ? Map.of()
            : domainClassifyService.findDomainIdsByTypeCodes(tenantId, distinctTypeCodes);

        Set<Long> domainIds = domainIdByTypeCode.values().stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, String> domainCodeById = loadDomainCodes(tenantId, domainIds);

        Map<Long, String> result = new LinkedHashMap<>();
        for (Long resId : resourceIds) {
            ResourceDescription res = resourceMap.get(resId);
            if (res == null || res.resourceType() == null) {
                continue;
            }
            String typeCode = resourceTypeCodeMap.get(res.resourceType());
            if (typeCode == null) {
                continue;
            }
            Long domainId = domainIdByTypeCode.get(typeCode);
            if (domainId != null && domainCodeById.containsKey(domainId)) {
                result.put(resId, domainCodeById.get(domainId));
            }
        }
        return result;
    }

    private Map<Long, RoleInfo> buildSourceRoleMap(List<GrantFact> entries,
                                                   Map<Long, RoleDescription> roleMap,
                                                   PermViewFilter filter,
                                                   Long tenantId) {
        if (roleMap.isEmpty()) {
            return Map.of();
        }

        Set<Long> roleIds = entries.stream()
            .map(GrantFact::roleId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        Set<Integer> roleTypeValues = roleIds.stream()
            .map(roleMap::get)
            .filter(Objects::nonNull)
            .map(RoleDescription::roleType)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Integer, String> roleTypeCodeMap = roleTypeValues.isEmpty() ? Map.of()
            : typeResolutionService.batchResolveTypeCodes(tenantId, "role_type", roleTypeValues);

        // sourceRoleMap 不做截断，始终放入所有来源角色。
        // sourceRoleLimit 仅在调用方按资源条目做截断（见 buildResourcePermissionView）。
        Map<Long, RoleInfo> map = new LinkedHashMap<>();
        for (Long roleId : roleIds) {
            RoleDescription role = roleMap.get(roleId);
            if (role != null) {
                String typeCode = roleTypeCodeMap.get(role.roleType());
                map.put(roleId, new RoleInfo(typeCode, role.externalId(), role.name()));
            }
        }
        return map;
    }

    private Map<Long, String> loadDomainCodes(Long tenantId, Set<Long> domainIds) {
        if (domainIds.isEmpty()) {
            return Map.of();
        }
        return bizDomainMapper.selectValidByIds(tenantId, domainIds).stream()
            .collect(Collectors.toMap(BizDomain::getId, BizDomain::getCode));
    }

    // ===== 分页 =====

    private PermViewResult paginate(
        List<GrantFact> entries, List<EffectiveOperationEntry> effectiveOperationEntries, PermViewFilter filter,
        Map<Long, ResourceDescription> resourceMap, Map<Long, OperationDefinition> operationMap,
        Map<Long, RoleDescription> roleMap, Map<Long, RoleInfo> sourceRoleMap,
        Map<Long, String> resourceTypeCodeMap, Map<Long, String> domainCodeMap,
        List<PresentationEntry> presentation, Map<Integer, String> resourceTypeCodes) {
        long totalCount = entries.size();
        int pageNum = filter.getPageNum() > 0 ? filter.getPageNum() : 1;
        int pageSize = filter.getPageSize() > 0 ? filter.getPageSize() : 20;

        // 分页延迟到调用方聚合后执行，此处返回全量已过滤条目
        return PermViewResult.builder()
            .entries(entries)
            .effectiveOperationEntries(effectiveOperationEntries)
            .presentation(presentation)
            .resourceTypeCodes(resourceTypeCodes)
            .resourceMap(resourceMap)
            .operationMap(operationMap)
            .roleMap(roleMap)
            .sourceRoleMap(sourceRoleMap)
            .resourceTypeCodeMap(resourceTypeCodeMap)
            .domainCodeMap(domainCodeMap)
            .totalCount(totalCount)
            .pageNum(pageNum)
            .pageSize(pageSize)
            .hasNext(false)
            .build();
    }
}
