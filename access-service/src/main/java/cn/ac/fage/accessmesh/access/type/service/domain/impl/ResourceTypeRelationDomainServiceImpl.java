package cn.ac.fage.accessmesh.access.type.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.type.entity.ResourceTypeRelation;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.mapper.ResourceTypeRelationMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * {@link ResourceTypeRelationDomainService} 实现。
 */
@Service
public class ResourceTypeRelationDomainServiceImpl implements ResourceTypeRelationDomainService {

    private final ResourceTypeRelationMapper relationMapper;
    private final TypeDefinitionMapper typeDefinitionMapper;

    public ResourceTypeRelationDomainServiceImpl(ResourceTypeRelationMapper relationMapper,
                                                 TypeDefinitionMapper typeDefinitionMapper) {
        this.relationMapper = relationMapper;
        this.typeDefinitionMapper = typeDefinitionMapper;
    }

    @Override
    public List<ResourceTypeRelation> selectByParentTypeIds(Long tenantId, Collection<Long> parentTypeIds, String relationKind) {
        if (parentTypeIds == null || parentTypeIds.isEmpty()) {
            return List.of();
        }
        List<ResourceTypeRelation> result = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(new LinkedHashSet<>(parentTypeIds)),
            batch -> result.addAll(relationMapper.selectByParentTypeIds(tenantId, batch, relationKind)));
        return result;
    }

    @Override
    public List<ResourceTypeRelation> selectByChildTypeIds(Long tenantId, Collection<Long> childTypeIds, String relationKind) {
        if (childTypeIds == null || childTypeIds.isEmpty()) {
            return List.of();
        }
        List<ResourceTypeRelation> result = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(new LinkedHashSet<>(childTypeIds)),
            batch -> result.addAll(relationMapper.selectByChildTypeIds(tenantId, batch, relationKind)));
        return result;
    }

    @Override
    public Map<Long, List<String>> findParentTypeCodesByChildTypeIds(Long tenantId, Collection<Long> childTypeIds, String relationKind) {
        List<ResourceTypeRelation> rows = selectByChildTypeIds(tenantId, childTypeIds, relationKind);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Set<Long> parentIds = rows.stream().map(ResourceTypeRelation::getParentTypeId).collect(Collectors.toSet());
        Map<Long, String> codeById = loadValidResourceTypeCodesByIds(tenantId, parentIds);
        Map<Long, Set<String>> grouped = new HashMap<>();
        for (ResourceTypeRelation row : rows) {
            String code = codeById.get(row.getParentTypeId());
            if (code != null) {
                grouped.computeIfAbsent(row.getChildTypeId(), ignored -> new TreeSet<>()).add(code);
            }
        }
        Map<Long, List<String>> result = new HashMap<>();
        grouped.forEach((childId, codes) -> result.put(childId, List.copyOf(codes)));
        return result;
    }

    @Override
    public Map<Long, List<String>> findChildTypeCodesByParentTypeIds(Long tenantId, Collection<Long> parentTypeIds, String relationKind) {
        List<ResourceTypeRelation> rows = selectByParentTypeIds(tenantId, parentTypeIds, relationKind);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Set<Long> childIds = rows.stream().map(ResourceTypeRelation::getChildTypeId).collect(Collectors.toSet());
        Map<Long, String> codeById = loadValidResourceTypeCodesByIds(tenantId, childIds);
        Map<Long, Set<String>> grouped = new HashMap<>();
        for (ResourceTypeRelation row : rows) {
            String code = codeById.get(row.getChildTypeId());
            if (code != null) {
                grouped.computeIfAbsent(row.getParentTypeId(), ignored -> new TreeSet<>()).add(code);
            }
        }
        Map<Long, List<String>> result = new HashMap<>();
        grouped.forEach((parentId, codes) -> result.put(parentId, List.copyOf(codes)));
        return result;
    }

    @Override
    public void replaceAssociationParents(Long tenantId, Long childTypeId, Collection<Long> parentTypeIds,
                                        Long actorId, LocalDateTime now) {
        relationMapper.deleteByChildTypeIdAndKind(tenantId, childTypeId, ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
        if (parentTypeIds == null || parentTypeIds.isEmpty()) {
            return;
        }
        List<ResourceTypeRelation> rows = new ArrayList<>();
        for (Long parentId : new LinkedHashSet<>(parentTypeIds)) {
            if (parentId == null) {
                continue;
            }
            ResourceTypeRelation relation = new ResourceTypeRelation();
            relation.setTenantId(tenantId);
            relation.setParentTypeId(parentId);
            relation.setChildTypeId(childTypeId);
            relation.setRelationKind(ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
            relation.setCreatedBy(actorId);
            relation.setCreatedAt(now);
            rows.add(relation);
        }
        if (!rows.isEmpty()) {
            relationMapper.insertRelations(rows);
        }
    }

    @Override
    public void replaceSubPermChildren(Long tenantId, Long parentTypeId, Collection<Long> childTypeIds,
                                       Long actorId, LocalDateTime now) {
        relationMapper.deleteByParentTypeIdAndKind(tenantId, parentTypeId, ResourceTypeRelation.KIND_SUB_PERM_CHILD);
        if (childTypeIds == null || childTypeIds.isEmpty()) {
            return;
        }
        List<ResourceTypeRelation> rows = new ArrayList<>();
        for (Long childId : new LinkedHashSet<>(childTypeIds)) {
            if (childId == null) {
                continue;
            }
            ResourceTypeRelation relation = new ResourceTypeRelation();
            relation.setTenantId(tenantId);
            relation.setParentTypeId(parentTypeId);
            relation.setChildTypeId(childId);
            relation.setRelationKind(ResourceTypeRelation.KIND_SUB_PERM_CHILD);
            relation.setCreatedBy(actorId);
            relation.setCreatedAt(now);
            rows.add(relation);
        }
        if (!rows.isEmpty()) {
            relationMapper.insertRelations(rows);
        }
    }

    @Override
    public void deleteByTypeIds(Long tenantId, Collection<Long> typeIds) {
        if (typeIds == null || typeIds.isEmpty()) {
            return;
        }
        SqlBatches.forEach(new ArrayList<>(new LinkedHashSet<>(typeIds)),
            batch -> relationMapper.deleteByTypeIds(tenantId, batch));
    }

    private Map<Long, String> loadValidResourceTypeCodesByIds(Long tenantId, Set<Long> typeIds) {
        if (typeIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> result = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(typeIds), batch -> {
            for (TypeDefinition td : typeDefinitionMapper.selectValidByIds(tenantId, Set.copyOf(batch))) {
                if ("resource_type".equals(td.getTypeKey()) && td.getTypeCode() != null) {
                    result.put(td.getId(), td.getTypeCode().toUpperCase(Locale.ROOT));
                }
            }
        });
        return result;
    }
}
