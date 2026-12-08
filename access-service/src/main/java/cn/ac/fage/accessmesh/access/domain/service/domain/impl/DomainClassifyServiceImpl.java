package cn.ac.fage.accessmesh.access.domain.service.domain.impl;

import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 域分类领域服务实现（T-ACCESS-169：消费 {@code biz_domain.classification_declared} 与
 * {@code biz_domain_resource_type}，类型码全大写标准化，多域重叠按 {@code biz_domain.id ASC} 确定性排序）。
 */
@Service
public class DomainClassifyServiceImpl implements DomainClassifyService {

    private final BizDomainMapper bizDomainMapper;
    private final BizDomainResourceTypeMapper bizDomainResourceTypeMapper;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final TypeResolutionService typeResolutionService;

    public DomainClassifyServiceImpl(BizDomainMapper bizDomainMapper,
                                     BizDomainResourceTypeMapper bizDomainResourceTypeMapper,
                                     TypeDefinitionDomainService typeDefinitionDomainService,
                                     TypeResolutionService typeResolutionService) {
        this.bizDomainMapper = bizDomainMapper;
        this.bizDomainResourceTypeMapper = bizDomainResourceTypeMapper;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.typeResolutionService = typeResolutionService;
    }

    @Override
    public Set<String> preloadCoveredTypeCodes(Long tenantId, DomainQueryMode mode, String domainCode) {
        Map<Long, String> validCodeByTypeId = loadValidResourceTypeCodesById(tenantId);
        Set<String> allValidCodes = new HashSet<>(validCodeByTypeId.values());
        if (mode == DomainQueryMode.ALL || domainCode == null || domainCode.isBlank()) {
            return allValidCodes;
        }
        Long domainId = typeResolutionService.resolveDomainId(tenantId, domainCode);
        if (domainId == null) {
            return Set.of();
        }
        BizDomain targetDomain = bizDomainMapper.selectValidById(domainId, tenantId);
        if (targetDomain == null) {
            return Set.of();
        }

        List<BizDomain> specificDomains = bizDomainMapper.selectNonGlobalByTenant(tenantId);
        Set<Long> specificDomainIds = specificDomains.stream().map(BizDomain::getId).collect(Collectors.toSet());
        BizDomain globalDomain = Boolean.TRUE.equals(targetDomain.getGlobal())
            ? targetDomain
            : bizDomainMapper.selectGlobalByTenant(tenantId);

        Map<Long, Set<String>> codesByDomainId = loadMappedTypeCodesByDomain(tenantId, validCodeByTypeId);

        Set<String> globalScope;
        if (globalDomain != null && Boolean.TRUE.equals(globalDomain.getClassificationDeclared())) {
            globalScope = codesByDomainId.getOrDefault(globalDomain.getId(), Set.of());
        } else {
            Set<String> claimed = new HashSet<>();
            for (Long specificId : specificDomainIds) {
                claimed.addAll(codesByDomainId.getOrDefault(specificId, Set.of()));
            }
            globalScope = new HashSet<>(allValidCodes);
            globalScope.removeAll(claimed);
        }

        if (Boolean.TRUE.equals(targetDomain.getGlobal())) {
            return globalScope;
        }

        // GLOBAL_PLUS：指定域自身声明的有效类型 ∪ 全局域实际范围
        Set<String> covered = new HashSet<>(globalScope);
        covered.addAll(codesByDomainId.getOrDefault(targetDomain.getId(), Set.of()));
        return covered;
    }

    @Override
    public Map<String, Long> findDomainIdsByTypeCodes(Long tenantId, Set<String> resourceTypeCodes) {
        if (resourceTypeCodes == null || resourceTypeCodes.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> validCodeByTypeId = loadValidResourceTypeCodesById(tenantId);
        List<BizDomain> specificDomains = bizDomainMapper.selectNonGlobalByTenant(tenantId).stream()
            .sorted(Comparator.comparing(BizDomain::getId, Comparator.nullsLast(Comparator.naturalOrder())))
            .toList();
        Map<Long, Set<String>> codesByDomainId = loadMappedTypeCodesByDomain(tenantId, validCodeByTypeId);
        BizDomain globalDomain = bizDomainMapper.selectGlobalByTenant(tenantId);
        boolean globalDeclared = globalDomain != null && Boolean.TRUE.equals(globalDomain.getClassificationDeclared());
        Set<String> globalDeclaredCodes = globalDeclared
            ? codesByDomainId.getOrDefault(globalDomain.getId(), Set.of())
            : Set.of();

        Map<String, Long> result = new LinkedHashMap<>();
        for (String typeCode : resourceTypeCodes) {
            if (typeCode == null || typeCode.isBlank()) {
                continue;
            }
            String normalized = typeCode.trim().toUpperCase(Locale.ROOT);
            Long domainId = specificDomains.stream()
                .filter(domain -> codesByDomainId.getOrDefault(domain.getId(), Set.of()).contains(normalized))
                .map(BizDomain::getId)
                .findFirst()
                .orElseGet(() -> {
                    if (globalDomain == null) {
                        return null;
                    }
                    // 对齐 preloadCoveredTypeCodes：全局域显式声明分类范围后，仅认其声明清单内的类型，不再无条件兜底
                    if (!globalDeclared || globalDeclaredCodes.contains(normalized)) {
                        return globalDomain.getId();
                    }
                    return null;
                });
            if (domainId != null) {
                result.put(typeCode, domainId);
            }
        }
        return result;
    }

    private Map<Long, String> loadValidResourceTypeCodesById(Long tenantId) {
        Map<Long, String> map = new HashMap<>();
        for (TypeDefinition td : typeDefinitionDomainService.selectByTenantAndTypeKey(tenantId, "resource_type")) {
            if (td.getId() != null && td.getTypeCode() != null && !td.getTypeCode().isBlank()) {
                map.put(td.getId(), td.getTypeCode().trim().toUpperCase(Locale.ROOT));
            }
        }
        return map;
    }

    private Map<Long, Set<String>> loadMappedTypeCodesByDomain(Long tenantId, Map<Long, String> validCodeByTypeId) {
        Map<Long, Set<String>> grouped = new HashMap<>();
        for (BizDomainResourceType row : bizDomainResourceTypeMapper.selectByTenantId(tenantId)) {
            String code = validCodeByTypeId.get(row.getResourceTypeId());
            if (code != null) {
                grouped.computeIfAbsent(row.getBizDomainId(), ignored -> new HashSet<>()).add(code);
            }
        }
        return grouped;
    }
}
