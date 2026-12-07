package cn.ac.fage.accessmesh.access.resource.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceAssociation;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceAssociationMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationPublication.Input;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationPublication.Plan;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationRuntime;
import cn.ac.fage.accessmesh.access.resource.service.domain.ServiceConfigDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.sync.guard.LocalProjectionOwner;
import cn.ac.fage.accessmesh.access.type.entity.ResourceTypeRelation;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.dto.req.ResourceKeyReq;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class ResourceAssociationDomainServiceImpl implements ResourceAssociationDomainService {
    private final ResourceAssociationMapper relations;
    private final ResourceEntityMapper resources;
    private final TypeDefinitionDomainService types;
    private final ResourceTypeRelationDomainService typeRelations;
    private final ServiceConfigDomainService services;
    private final ResourceTypeOwnershipGuard ownership;
    private final TreeWriteLockSupport locks;
    private final RoleResourcePermissionDomainService grants;
    private final PermissionConditionDomainService conditions;
    private final AutoGrantMaterializationDomainService autoGrants;

    public ResourceAssociationDomainServiceImpl(ResourceAssociationMapper relations, ResourceEntityMapper resources,
            TypeDefinitionDomainService types, ResourceTypeRelationDomainService typeRelations,
            ServiceConfigDomainService services, ResourceTypeOwnershipGuard ownership,
            TreeWriteLockSupport locks, RoleResourcePermissionDomainService grants,
            PermissionConditionDomainService conditions,
            AutoGrantMaterializationDomainService autoGrants) {
        this.relations = relations;
        this.resources = resources;
        this.types = types;
        this.typeRelations = typeRelations;
        this.services = services;
        this.ownership = ownership;
        this.locks = locks;
        this.grants = grants;
        this.conditions = conditions;
        this.autoGrants = autoGrants;
    }

    private List<ResourceAssociation> findByPrimaryIds(Long tenantId, Collection<Long> primaryIds) {
        List<ResourceAssociation> result = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(primaryIds), ids -> result.addAll(relations.selectByPrimaryIds(tenantId, ids)));
        return result;
    }

    private List<ResourceAssociation> findByExclusiveIds(Long tenantId, Collection<Long> exclusiveIds) {
        List<ResourceAssociation> result = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(exclusiveIds), ids -> result.addAll(relations.selectByExclusiveIds(tenantId, ids)));
        return result;
    }

    @Override
    public void assertTypeChangeAllowed(Long tenantId, Long typeId,
                                        ResourceTypeOwnershipGuard.Ownership nextOwnership,
                                        ResourceAssociationDeclaration nextDeclaration) {
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        var current = types.selectValidByIds(tenantId, Set.of(typeId));
        if (current.isEmpty()) throw new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(), "类型不存在");
        TypeDefinition type = current.getFirst();
        if (!"resource_type".equals(type.getTypeKey())) return;
        ResourceAssociationDeclaration currentDeclaration = declarationOf(tenantId, type);
        boolean associationChanged = !currentDeclaration.equals(nextDeclaration);
        boolean ownershipChanged = !ownership.ownershipOf(type).equals(nextOwnership);
        if (!associationChanged && !ownershipChanged) return;
        if (ownershipChanged || nextDeclaration.mode() != Mode.NONE) {
            List<String> childCodes = typeRelations.findChildTypeCodesByParentTypeIds(
                tenantId, Set.of(typeId), ResourceTypeRelation.KIND_ASSOCIATION_PARENT)
                .getOrDefault(typeId, List.of());
            for (String childCode : childCodes) {
                if (!Objects.equals(childCode, type.getTypeCode())) {
                    throw conflict("类型仍作为关联类型的主类型，不能改变维护来源或启用递归关系: " + childCode);
                }
            }
        }
        if (!associationChanged) return;
        if (Boolean.TRUE.equals(type.getIsSystem()) || resources.hasResourceHistoryForType(tenantId, type.getTypeValue())
            || relations.hasTypeHistory(tenantId, type.getId(), type.getTypeValue())
            || grants.hasBusinessGrantHistoryForTypes(tenantId, Set.of(type.getTypeValue()))) {
            throw conflict("类型曾有资源、关系或业务授权，包含已删除历史，不允许改变关系用途");
        }
    }

    @Override
    public void assertTypesDeletable(Long tenantId, Set<Long> typeIds) {
        if (typeIds.isEmpty()) return;
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        List<TypeDefinition> targets = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(typeIds), ids -> targets.addAll(types.selectValidByIds(tenantId, Set.copyOf(ids))));
        Set<Long> resourceTypeIds = targets.stream()
            .filter(type -> "resource_type".equals(type.getTypeKey()))
            .map(TypeDefinition::getId)
            .collect(Collectors.toSet());
        if (resourceTypeIds.isEmpty()) return;
        SqlBatches.forEach(new ArrayList<>(resourceTypeIds), ids -> {
            if (!relations.selectBySharedTypeIds(tenantId, ids).isEmpty()) {
                throw conflict("通用类型仍被主资源引用，请先解除引用");
            }
        });
        List<ResourceTypeRelation> children = typeRelations.selectByParentTypeIds(
            tenantId, resourceTypeIds, ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
        Set<Long> externalChildIds = children.stream()
            .map(ResourceTypeRelation::getChildTypeId)
            .filter(childId -> !typeIds.contains(childId))
            .collect(Collectors.toSet());
        if (!externalChildIds.isEmpty()) {
            List<TypeDefinition> activeChildren = types.selectValidByIds(tenantId, externalChildIds);
            if (!activeChildren.isEmpty()) {
                throw conflict("类型仍被允许主类型声明引用: " + activeChildren.getFirst().getTypeCode());
            }
        }
    }

    @Override
    public Set<Long> expandResourceDeletion(Long tenantId, Set<Long> resourceIds) {
        if (resourceIds.isEmpty()) return Set.of();
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        Set<Long> result = new HashSet<>(resourceIds);
        findByPrimaryIds(tenantId, resourceIds).stream().map(ResourceAssociation::getExclusiveResourceId)
            .filter(Objects::nonNull).forEach(result::add);
        return Set.copyOf(result);
    }

    @Override
    public void removeResourceAssociations(Long tenantId, Set<Long> resourceIds, Long actorId) {
        if (resourceIds.isEmpty()) return;
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        LocalDateTime now = LocalDateTime.now();
        List<ResourceEntity> deleted = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(resourceIds), ids -> deleted.addAll(resources.selectIdentityHistoryByIds(tenantId, ids)));
        var relatedTypes = runtimeTypes(tenantId, deleted.stream().map(ResourceEntity::getResourceType).collect(Collectors.toSet()));
        Set<Long> associationIds = deleted.stream()
            .filter(row -> row.getSourceEntityId() != null || relatedTypes.containsKey(row.getResourceType()))
            .map(ResourceEntity::getId).collect(Collectors.toSet());
        SqlBatches.forEach(new ArrayList<>(resourceIds), ids -> relations.softDeleteByResourceIds(tenantId, ids, actorId, now));
        var removed = grants.selectAssociationGrants(tenantId, associationIds, true);
        removeGrants(tenantId, removed, now);
        if (!removed.isEmpty()) PermissionChangeContext.markRoles(tenantId,
            autoGrants.recompute(tenantId, removed.stream().map(RoleResourcePermissionDomainService.AssociationGrant::roleId).collect(Collectors.toSet()), Set.of()));
        recycleConditions(tenantId, removed);
    }

    @Override
    public boolean isAssociationAwareType(Long tenantId, String resourceTypeCode) {
        String normalizedCode = resourceTypeCode == null ? null : resourceTypeCode.trim().toUpperCase(Locale.ROOT);
        List<TypeDefinition> directory = types.selectByTenantAndTypeKey(tenantId, "resource_type");
        TypeDefinition target = directory.stream()
            .filter(type -> Objects.equals(type.getTypeCode(), normalizedCode))
            .findFirst().orElse(null);
        if (target == null) {
            return false;
        }
        if (Mode.parseColumn(target.getAssociationMode()) != Mode.NONE) {
            return true;
        }
        if (!typeRelations.selectByParentTypeIds(tenantId, Set.of(target.getId()), ResourceTypeRelation.KIND_ASSOCIATION_PARENT).isEmpty()) {
            return true;
        }
        return resources.hasSourceIdentities(tenantId, target.getTypeValue());
    }

    private record EntityKey(Integer type, String code, String codeType) {}
    private record PublicationFacts(Map<String, TypeDefinition> typesByCode, Map<Integer, TypeDefinition> typesByValue,
            Map<Long, ResourceAssociationDeclaration> declarationsByTypeId,
            Map<EntityKey, ResourceEntity> entities, Map<Long, ResourceEntity> entitiesById,
            Map<Long, Long> owners, Map<Long, Set<Long>> references, Map<EntityKey, Set<String>> retiredIdentities,
            boolean sourceEnabled) {}

    @Override
    public Map<ResourceKeyReq, Plan> preparePublications(Long tenantId, String source, List<Input> inputs) {
        if (inputs.isEmpty()) return Map.of();
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        List<TypeDefinition> allTypes = types.selectByTenantAndTypeKey(tenantId, "resource_type");
        Map<String, TypeDefinition> byCode = allTypes.stream()
            .collect(Collectors.toMap(TypeDefinition::getTypeCode, type -> type));
        Map<Integer, TypeDefinition> byValue = allTypes.stream()
            .collect(Collectors.toMap(TypeDefinition::getTypeValue, type -> type));
        Map<Long, ResourceAssociationDeclaration> declarationsByTypeId = loadDeclarations(tenantId, allTypes);

        Set<ResourceKeyReq> keys = new HashSet<>();
        for (Input input : inputs) {
            keys.add(input.resource());
            if (input.treeParent() != null) keys.add(input.treeParent());
            if (input.owner() != null) keys.add(new ResourceKeyReq(input.owner().resourceTypeCode(), input.owner().code(), input.owner().normalizedCodeType()));
        }
        Set<Integer> values = keys.stream().map(ResourceKeyReq::resourceTypeCode).map(byCode::get).filter(Objects::nonNull)
            .map(TypeDefinition::getTypeValue).collect(Collectors.toSet());
        Set<String> codes = keys.stream().map(ResourceKeyReq::code).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<String> codeTypes = keys.stream().map(ResourceKeyReq::normalizedCodeType).collect(Collectors.toSet());
        Map<EntityKey, ResourceEntity> current = new HashMap<>();
        Map<EntityKey, Set<String>> retired = new HashMap<>();
        if (!values.isEmpty() && !codes.isEmpty()) {
            SqlBatches.forEach(new ArrayList<>(codes), batch -> {
                for (ResourceEntity row : resources.selectByTypesAndCodesAndCodeTypes(tenantId, values, Set.copyOf(batch), codeTypes)) {
                    current.put(entityKey(row), row);
                }
                for (ResourceEntity row : resources.selectSourceIdentityHistory(tenantId, values, Set.copyOf(batch), codeTypes)) {
                    retired.computeIfAbsent(entityKey(row), ignored -> new HashSet<>()).add(row.getSourceEntityId());
                }
            });
        }
        Map<Long, ResourceEntity> byId = current.values().stream().collect(Collectors.toMap(ResourceEntity::getId, row -> row));
        Map<Long, Long> owners = findByExclusiveIds(tenantId, byId.keySet()).stream()
            .collect(Collectors.toMap(ResourceAssociation::getExclusiveResourceId, ResourceAssociation::getPrimaryResourceId));
        Set<Long> absentOwners = new HashSet<>(owners.values());
        absentOwners.removeAll(byId.keySet());
        SqlBatches.forEach(new ArrayList<>(absentOwners), ids -> resources.selectValidByIds(tenantId, Set.copyOf(ids))
            .forEach(row -> byId.put(row.getId(), row)));
        Map<Long, Set<Long>> references = new HashMap<>();
        for (ResourceAssociation row : findByPrimaryIds(tenantId, byId.keySet())) {
            if (row.getSharedTypeId() != null) references.computeIfAbsent(row.getPrimaryResourceId(), ignored -> new HashSet<>()).add(row.getSharedTypeId());
        }
        boolean enabled = source != null && !LocalProjectionOwner.isInternalSourceService(source)
            && ServiceConfigDomainService.isRegisteredAndEnabled(services.selectByTenantAndServiceCode(tenantId, source));
        PublicationFacts facts = new PublicationFacts(byCode, byValue, declarationsByTypeId, current, byId, owners, references, retired, enabled);
        Map<ResourceKeyReq, Plan> result = new LinkedHashMap<>();
        for (Input input : inputs) result.put(input.resource(), preparePublication(source, input, facts));
        Map<ResourceKeyReq, Long> detachedPrimaries = new HashMap<>();
        result.forEach((key, plan) -> {
            if (plan.valid() && !plan.removedTypeIds().isEmpty()) detachedPrimaries.put(key,
                current.get(new EntityKey(byCode.get(key.resourceTypeCode()).getTypeValue(), key.code(), key.normalizedCodeType())).getId());
        });
        if (!detachedPrimaries.isEmpty()) {
            var childGrants = grants.selectAssociationGrants(tenantId, Set.copyOf(detachedPrimaries.values()), false);
            Map<Long, Integer> typeValues = byCode.values().stream().collect(Collectors.toMap(TypeDefinition::getId, TypeDefinition::getTypeValue));
            detachedPrimaries.forEach((key, primaryId) -> {
                Plan plan = result.get(key);
                Set<Integer> removedValues = plan.removedTypeIds().stream().map(typeValues::get).filter(Objects::nonNull).collect(Collectors.toSet());
                result.put(key, plan.withRemovedGrants(childGrants.stream().filter(row -> primaryId.equals(row.primaryId())
                    && removedValues.contains(row.resourceType())).toList()));
            });
        }
        return Map.copyOf(result);
    }

    private Plan preparePublication(String source, Input input, PublicationFacts facts) {
        TypeDefinition type = facts.typesByCode().get(input.resource().resourceTypeCode());
        if (type == null) return missing("RESOURCE_TYPE_NOT_FOUND");
        if (!facts.sourceEnabled() || !ownership.ownershipOf(type).syncOwnedBy(source)) {
            return Plan.failure("SECURITY_DENIED", "RESOURCE_TYPE_OWNERSHIP_DENIED");
        }
        ResourceAssociationDeclaration declared = facts.declarationsByTypeId().getOrDefault(type.getId(), ResourceAssociationDeclaration.NONE);
        EntityKey key = new EntityKey(type.getTypeValue(), input.resource().code(), input.resource().normalizedCodeType());
        ResourceEntity current = facts.entities().get(key);
        String identity = input.sourceEntityId();
        if (identity == null || identity.isBlank() || identity.length() > 256 || !identity.equals(identity.trim())
            || current != null && current.getSourceEntityId() != null && !identity.equals(current.getSourceEntityId())
            || "UPSERT".equals(input.operation()) && current == null && facts.retiredIdentities().getOrDefault(key, Set.of()).contains(identity)) {
            return identityConflict();
        }
        if (!"UPSERT".equals(input.operation())) {
            return new Plan(null, null, true, identity, null, false, Set.of(), Set.of(), true);
        }
        Long ownerId = null;
        boolean createOwnership = false;
        if (declared.mode() == Mode.EXCLUSIVE) {
            Long previousOwner = current == null ? null : facts.owners().get(current.getId());
            ResourceEntity owner;
            if (input.owner() != null) {
                if (!declared.parentTypeCodes().contains(input.owner().resourceTypeCode())) return invalidPublication();
                TypeDefinition ownerType = facts.typesByCode().get(input.owner().resourceTypeCode());
                if (ownerType == null) return missing("ASSOCIATION_OWNER_NOT_FOUND");
                if (Mode.parseColumn(ownerType.getAssociationMode()) != Mode.NONE
                    || !declared.parentTypeCodes().contains(ownerType.getTypeCode())) return invalidPublication();
                if (!ownership.ownershipOf(ownerType).syncOwnedBy(source)) {
                    return Plan.failure("SECURITY_DENIED", "RESOURCE_TYPE_OWNERSHIP_DENIED");
                }
                owner = facts.entities().get(new EntityKey(ownerType.getTypeValue(), input.owner().code(), input.owner().normalizedCodeType()));
                if (owner == null) return missing("ASSOCIATION_OWNER_NOT_FOUND");
                if (owner.getSourceEntityId() == null) return missing("ASSOCIATION_OWNER_NOT_READY");
                if (!Objects.equals(owner.getSourceEntityId(), input.owner().sourceEntityId())) return identityConflict();
            } else {
                owner = previousOwner == null ? null : facts.entitiesById().get(previousOwner);
                if (owner == null) return invalidPublication();
                if (owner.getSourceEntityId() == null) return missing("ASSOCIATION_OWNER_NOT_READY");
            }
            TypeDefinition ownerType = facts.typesByValue().get(owner.getResourceType());
            if (ownerType == null || Mode.parseColumn(ownerType.getAssociationMode()) != Mode.NONE
                || !declared.parentTypeCodes().contains(ownerType.getTypeCode())) return invalidPublication();
            if (!ownership.ownershipOf(ownerType).syncOwnedBy(source)) {
                return Plan.failure("SECURITY_DENIED", "RESOURCE_TYPE_OWNERSHIP_DENIED");
            }
            ownerId = owner.getId();
            if (previousOwner != null && !previousOwner.equals(ownerId)) return invalidPublication();
            createOwnership = previousOwner == null;
            if (input.treeParent() != null) {
                TypeDefinition treeType = facts.typesByCode().get(input.treeParent().resourceTypeCode());
                ResourceEntity treeParent = treeType == null ? null : facts.entities().get(new EntityKey(treeType.getTypeValue(),
                    input.treeParent().code(), input.treeParent().normalizedCodeType()));
                if (treeParent == null) return missing("PARENT_RESOURCE_NOT_FOUND");
                if (!Objects.equals(facts.owners().get(treeParent.getId()), ownerId)) return invalidPublication();
            }
        } else if (input.owner() != null) return invalidPublication();
        Set<Long> added = new HashSet<>();
        Set<Long> removed = new HashSet<>();
        if (input.referencedTypes() != null) {
            if (declared.mode() != Mode.NONE || input.referencedTypes().size() > 200) return invalidPublication();
            Set<Long> desired = new HashSet<>();
            for (String code : input.referencedTypes()) {
                TypeDefinition target = facts.typesByCode().get(code);
                if (target == null) return missing("ASSOCIATION_TYPE_NOT_FOUND");
                ResourceAssociationDeclaration targetDeclaration = facts.declarationsByTypeId().getOrDefault(target.getId(), ResourceAssociationDeclaration.NONE);
                if (targetDeclaration.mode() != Mode.SHARED || !targetDeclaration.parentTypeCodes().contains(type.getTypeCode())
                    || !ResourceTypeOwnershipGuard.MODE_MANAGED.equals(ownership.ownershipOf(target).managedMode())) return invalidPublication();
                desired.add(target.getId());
            }
            Set<Long> previous = current == null ? Set.of() : facts.references().getOrDefault(current.getId(), Set.of());
            added.addAll(desired); added.removeAll(previous);
            removed.addAll(previous); removed.removeAll(desired);
        }
        boolean matches = current != null && identity.equals(current.getSourceEntityId()) && !createOwnership && added.isEmpty() && removed.isEmpty();
        return new Plan(null, null, true, identity, ownerId, createOwnership, Set.copyOf(added), Set.copyOf(removed), matches);
    }

    @Override
    public void applyPublication(Long tenantId, Long resourceId, Plan plan, Long actorId) {
        if (!plan.valid()) throw invalid("失败的关系预校验结果不可写入");
        if (!plan.identityRequired()) return;
        locks.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        // 零物理外键下由锁内应用层守卫二次兜底同租户目标存在性（防绕过 prepare 的跨租户或无效 ID 写入）
        Set<Long> requiredResourceIds = new HashSet<>();
        requiredResourceIds.add(resourceId);
        if (plan.createOwnership() && plan.ownerId() != null) {
            requiredResourceIds.add(plan.ownerId());
        }
        List<ResourceEntity> validResources = resources.selectValidByIds(tenantId, requiredResourceIds);
        if (validResources.size() != requiredResourceIds.size()) {
            throw conflict("关联写入目标资源不存在或不属于当前租户");
        }
        if (!plan.addedTypeIds().isEmpty()) {
            List<TypeDefinition> validTypes = types.selectValidByIds(tenantId, plan.addedTypeIds());
            if (validTypes.size() != plan.addedTypeIds().size()) {
                throw conflict("关联写入目标通用类型不存在或不属于当前租户");
            }
        }
        LocalDateTime now = LocalDateTime.now();
        if (plan.createOwnership()) relations.insertExclusive(tenantId, plan.ownerId(), resourceId, actorId, now);
        if (!plan.removedTypeIds().isEmpty()) relations.softDeleteShared(tenantId, resourceId, plan.removedTypeIds(), actorId, now);
        if (!plan.addedTypeIds().isEmpty()) relations.insertShared(tenantId, resourceId, plan.addedTypeIds(), actorId, now);
        removeGrants(tenantId, plan.removedGrants(), now);
    }

    private void removeGrants(Long tenantId, List<RoleResourcePermissionDomainService.AssociationGrant> rows, LocalDateTime now) {
        if (rows.isEmpty()) return;
        PermissionChangeContext.markRoles(tenantId,
            rows.stream().map(RoleResourcePermissionDomainService.AssociationGrant::roleId).collect(Collectors.toSet()));
        SqlBatches.forEach(rows.stream().map(RoleResourcePermissionDomainService.AssociationGrant::id).toList(),
            ids -> grants.softDeleteBatch(tenantId, ids, now));
    }

    private void recycleConditions(Long tenantId, List<RoleResourcePermissionDomainService.AssociationGrant> rows) {
        Set<Long> ids = rows.stream().map(RoleResourcePermissionDomainService.AssociationGrant::conditionId).filter(Objects::nonNull).collect(Collectors.toSet());
        SqlBatches.forEach(new ArrayList<>(ids), batch -> conditions.recycleOrphanInlineConditions(tenantId, Set.copyOf(batch)));
    }

    @Override
    public void finishPublications(Long tenantId, Collection<Plan> plans) {
        recycleConditions(tenantId, plans.stream().flatMap(plan -> plan.removedGrants().stream()).toList());
    }

    private static EntityKey entityKey(ResourceEntity row) { return new EntityKey(row.getResourceType(), row.getCode(), row.getCodeType()); }
    private static Plan missing(String reason) { return Plan.failure("DEPENDENCY_MISSING", reason); }
    private static Plan identityConflict() { return Plan.failure("NON_RETRYABLE", "RESOURCE_ASSOCIATION_IDENTITY_CONFLICT"); }
    private static Plan invalidPublication() { return Plan.failure("NON_RETRYABLE", "RESOURCE_ASSOCIATION_INVALID"); }

    @Override
    public CandidateScope candidateScope(Long tenantId, ResourceKeyReq parent, String childTypeCode) {
        Set<String> requestedTypes = new HashSet<>(List.of(parent.resourceTypeCode(), childTypeCode));
        Map<String, TypeDefinition> definitions = types.selectResourceTypesByCodes(tenantId, requestedTypes).stream()
            .collect(Collectors.toMap(TypeDefinition::getTypeCode, type -> type));
        TypeDefinition primaryType = definitions.get(parent.resourceTypeCode());
        TypeDefinition childType = definitions.get(childTypeCode);
        if (primaryType == null || childType == null) throw new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(), "资源类型不存在");
        ResourceEntity primary = resources.selectByTypeCodeAndCodeType(tenantId, primaryType.getTypeValue(), parent.code(), parent.normalizedCodeType());
        requireActivePrimary(primary);
        ResourceAssociationDeclaration child = declarationOf(tenantId, childType);
        if (child.mode() != Mode.NONE) {
            if (!child.parentTypeCodes().contains(primaryType.getTypeCode())) throw missingAssociation("当前主类型不能使用该关联类型");
            if (primary.getSourceEntityId() == null) throw missingAssociation("主资源来源身份尚未发布");
            if (child.mode() == Mode.SHARED && !relations.selectSharedTypeIds(tenantId, primary.getId()).contains(childType.getId())) {
                throw missingAssociation("主资源尚未引用该通用类型");
            }
        }
        return new CandidateScope(primary.getId(), childType, child.mode());
    }

    @Override
    public Map<Long, OwnerView> describeOwners(Long tenantId, List<ResourceEntity> entities) {
        if (entities.isEmpty()) return Map.of();
        Set<Integer> values = entities.stream().map(ResourceEntity::getResourceType).collect(Collectors.toSet());
        Map<Integer, TypeDefinition> definitions = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(values), batch -> types.selectResourceTypesByValues(tenantId, Set.copyOf(batch))
            .forEach(type -> definitions.put(type.getTypeValue(), type)));
        Map<Long, Mode> modes = new HashMap<>();
        Set<Long> exclusive = new HashSet<>();
        for (ResourceEntity entity : entities) {
            TypeDefinition type = definitions.get(entity.getResourceType());
            if (type == null) throw new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(), "资源所属类型不存在");
            Mode mode = Mode.parseColumn(type.getAssociationMode());
            if (mode != Mode.NONE) modes.put(entity.getId(), mode);
            if (mode == Mode.EXCLUSIVE) exclusive.add(entity.getId());
        }
        Map<Long, Long> ownerIds = findByExclusiveIds(tenantId, exclusive).stream()
            .collect(Collectors.toMap(ResourceAssociation::getExclusiveResourceId, ResourceAssociation::getPrimaryResourceId));
        Map<Long, ResourceEntity> owners = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(new HashSet<>(ownerIds.values())), ids -> resources.selectValidByIds(tenantId, Set.copyOf(ids))
            .forEach(owner -> owners.put(owner.getId(), owner)));
        Set<Integer> ownerTypes = owners.values().stream().map(ResourceEntity::getResourceType).collect(Collectors.toSet());
        ownerTypes.removeAll(definitions.keySet());
        SqlBatches.forEach(new ArrayList<>(ownerTypes), batch -> types.selectResourceTypesByValues(tenantId, Set.copyOf(batch))
            .forEach(type -> definitions.put(type.getTypeValue(), type)));
        Map<Long, OwnerView> result = new HashMap<>();
        modes.forEach((id, mode) -> {
            ResourceEntity owner = owners.get(ownerIds.get(id));
            TypeDefinition ownerType = owner == null ? null : definitions.get(owner.getResourceType());
            result.put(id, new OwnerView(mode, owner, ownerType == null ? null : ownerType.getTypeCode()));
        });
        return Map.copyOf(result);
    }

    @Override
    public DetailView describeResource(Long tenantId, ResourceEntity entity) {
        OwnerView view = describeOwners(tenantId, List.of(entity)).getOrDefault(entity.getId(), OwnerView.NONE);
        List<Long> referenceIds = relations.selectSharedTypeIds(tenantId, entity.getId());
        List<TypeDefinition> referenced = referenceIds.isEmpty() ? List.of() : types.selectValidByIds(tenantId, Set.copyOf(referenceIds));
        if (referenced.size() != referenceIds.size()) throw conflict("存在指向无效类型的引用");
        List<TypeDefinition> ownTypes = types.selectResourceTypesByValues(tenantId, Set.of(entity.getResourceType()));
        if (ownTypes.isEmpty()) throw new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(), "资源所属类型不存在");
        TypeDefinition type = ownTypes.getFirst();
        return new DetailView(view, referenced.stream().map(TypeDefinition::getTypeCode).sorted().toList(),
            relations.countExclusive(tenantId, entity.getId()), view.mode() == Mode.SHARED ? relations.countReferences(tenantId, type.getId()) : 0,
            ownership.ownershipOf(type).syncSourceService());
    }

    @Override
    public TypeCandidates candidateTypes(Long tenantId, String parentTypeCode, ResourceKeyReq parent) {
        String normalizedParentCode = parentTypeCode == null ? null : parentTypeCode.trim().toUpperCase(Locale.ROOT);
        List<TypeDefinition> directory = types.selectByTenantAndTypeKey(tenantId, "resource_type");
        TypeDefinition primaryType = directory.stream().filter(type -> type.getTypeCode().equals(normalizedParentCode)).findFirst()
            .orElseThrow(() -> new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(), "主类型不存在"));
        Map<Long, ResourceAssociationDeclaration> declarations = loadDeclarations(tenantId, directory);
        Set<Long> referenced = Set.of();
        if (parent != null) {
            ResourceEntity primary = resources.selectByTypeCodeAndCodeType(tenantId, primaryType.getTypeValue(), parent.code(), parent.normalizedCodeType());
            requireActivePrimary(primary);
            referenced = Set.copyOf(relations.selectSharedTypeIds(tenantId, primary.getId()));
        }
        Set<String> known = new HashSet<>();
        Set<String> excluded = new HashSet<>();
        for (TypeDefinition type : directory) {
            known.add(type.getTypeCode());
            ResourceAssociationDeclaration declared = declarations.getOrDefault(type.getId(), ResourceAssociationDeclaration.NONE);
            if (declared.mode() == Mode.NONE) continue;
            if (!declared.parentTypeCodes().contains(normalizedParentCode)
                || parent != null && declared.mode() == Mode.SHARED && !referenced.contains(type.getId())) {
                excluded.add(type.getTypeCode());
            }
        }
        return new TypeCandidates(Set.copyOf(known), Set.copyOf(excluded));
    }

    private static void requireActivePrimary(ResourceEntity primary) {
        if (primary == null) throw new BizException(AccessErrorCode.RESOURCE_NOT_FOUND.getCode(), "主资源不存在");
        if (!Integer.valueOf(1).equals(primary.getStatus())) throw missingAssociation("主资源已停用");
    }
    private static BizException missingAssociation(String message) { return new BizException(AccessErrorCode.RESOURCE_ASSOCIATION_REQUIRED.getCode(), message); }

    @Override
    public Map<Integer, ResourceAssociationRuntime.TypeRule> runtimeTypes(Long tenantId, Set<Integer> values) {
        if (values == null || values.isEmpty()) return Map.of();
        List<TypeDefinition> historyTypes = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(values), batch ->
            historyTypes.addAll(types.selectResourceTypeHistoryByValues(tenantId, Set.copyOf(batch))));
        List<TypeDefinition> associatedTypes = historyTypes.stream()
            .filter(type -> Mode.parseColumn(type.getAssociationMode()) != Mode.NONE)
            .toList();
        if (associatedTypes.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> parentsByChild = typeRelations.findParentTypeCodesByChildTypeIds(
            tenantId, associatedTypes.stream().map(TypeDefinition::getId).collect(Collectors.toSet()),
            ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
        Map<Integer, ResourceAssociationRuntime.TypeRule> result = new HashMap<>();
        for (TypeDefinition type : associatedTypes) {
            Mode mode = Mode.parseColumn(type.getAssociationMode());
            Set<String> parentCodes = Set.copyOf(parentsByChild.getOrDefault(type.getId(), List.of()));
            result.put(type.getTypeValue(), new ResourceAssociationRuntime.TypeRule(
                type.getId(), type.getTypeValue(), type.getTypeCode(), mode, parentCodes, Long.valueOf(0).equals(type.getDeleteFlag())));
        }
        return Map.copyOf(result);
    }

    @Override
    public ResourceAssociationRuntime.Context runtimeContext(Long tenantId, String parentTypeCode, Long primaryId,
            Map<Integer, ResourceAssociationRuntime.TypeRule> rules) {
        Set<Integer> applicable = new HashSet<>();
        ResourceEntity primary = primaryId == null ? null : resources.selectValidById(tenantId, primaryId);
        if (primary == null || !Integer.valueOf(1).equals(primary.getStatus()) || primary.getSourceEntityId() == null) {
            return new ResourceAssociationRuntime.Context(primaryId, rules, applicable);
        }
        var primaryTypes = types.selectResourceTypesByValues(tenantId, Set.of(primary.getResourceType()));
        if (primaryTypes.isEmpty() || !primaryTypes.getFirst().getTypeCode().equals(parentTypeCode)
            || Mode.parseColumn(primaryTypes.getFirst().getAssociationMode()) != Mode.NONE) {
            return new ResourceAssociationRuntime.Context(primaryId, rules, applicable);
        }
        Set<Long> references = rules.values().stream().anyMatch(rule -> rule.mode() == Mode.SHARED)
            ? Set.copyOf(relations.selectSharedTypeIds(tenantId, primaryId)) : Set.of();
        for (var rule : rules.values()) {
            if (rule.active() && rule.parentTypes().contains(parentTypeCode)
                && (rule.mode() == Mode.EXCLUSIVE || references.contains(rule.id()))) {
                applicable.add(rule.value());
            }
        }
        return new ResourceAssociationRuntime.Context(primaryId, rules, applicable);
    }

    @Override
    public Map<Long, ResourceEntity> runtimeResources(Long tenantId, ResourceAssociationRuntime.Context context, Set<Long> ids) {
        if (ids.isEmpty() || context.applicableTypes().isEmpty()) return Map.of();
        List<ResourceEntity> rows = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(ids), batch -> rows.addAll(resources.selectValidByIds(tenantId, Set.copyOf(batch))));
        Set<Long> exclusiveIds = rows.stream().filter(row -> context.applicable(row.getResourceType())
            && context.types().get(row.getResourceType()).mode() == Mode.EXCLUSIVE).map(ResourceEntity::getId).collect(Collectors.toSet());
        Map<Long, Long> ownerIds = findByExclusiveIds(tenantId, exclusiveIds).stream()
            .collect(Collectors.toMap(ResourceAssociation::getExclusiveResourceId, ResourceAssociation::getPrimaryResourceId));
        Map<Long, ResourceEntity> result = new HashMap<>();
        for (ResourceEntity row : rows) {
            if (!Integer.valueOf(1).equals(row.getStatus()) || !context.applicable(row.getResourceType())) continue;
            if (context.types().get(row.getResourceType()).mode() == Mode.EXCLUSIVE
                && (row.getSourceEntityId() == null || !Objects.equals(ownerIds.get(row.getId()), context.primaryId()))) continue;
            result.put(row.getId(), row);
        }
        return Map.copyOf(result);
    }

    @Override
    public List<ResourceEntity> exclusiveScope(Long tenantId, ResourceAssociationRuntime.Context context, Set<Integer> values) {
        Set<Integer> allowed = values.stream().filter(context::applicable)
            .filter(type -> context.types().get(type).mode() == Mode.EXCLUSIVE).collect(Collectors.toSet());
        return allowed.isEmpty() ? List.of() : resources.selectExclusiveScope(tenantId, context.primaryId(), allowed);
    }

    @Override
    public Map<Long, Set<Long>> relatedAncestorClosures(Long tenantId, ResourceAssociationRuntime.Context context, Set<Long> ids) {
        return relatedClosures(tenantId, context, ids, false);
    }

    @Override
    public Map<Long, Set<Long>> relatedDescendantClosures(Long tenantId, ResourceAssociationRuntime.Context context, Set<Long> ids) {
        return relatedClosures(tenantId, context, ids, true);
    }

    private Map<Long, Set<Long>> relatedClosures(Long tenantId, ResourceAssociationRuntime.Context context, Set<Long> ids, boolean descendants) {
        Set<Integer> exclusive = context.types().values().stream().filter(type -> type.mode() == Mode.EXCLUSIVE)
            .map(ResourceAssociationRuntime.TypeRule::value).collect(Collectors.toSet());
        Map<Long, Set<Long>> result = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(ids), batch -> {
            for (var row : resources.selectRelatedAncestorClosures(tenantId, context.primaryId(), Set.copyOf(batch), exclusive, descendants)) {
                result.computeIfAbsent(row.getTargetId(), ignored -> new HashSet<>()).add(row.getClosureId());
            }
        });
        return result;
    }

    @Override
    public void validateGrantBindings(Long tenantId, List<GrantBinding> bindings) {
        if (bindings.isEmpty()) return;
        var rules = runtimeTypes(tenantId, bindings.stream().map(GrantBinding::childType).collect(Collectors.toSet()));
        List<GrantBinding> related = bindings.stream().filter(b -> rules.containsKey(b.childType())).toList();
        if (related.isEmpty()) return;
        Set<Long> ids = new HashSet<>();
        related.forEach(b -> { if (b.parentId() != null) ids.add(b.parentId()); if (b.childId() != null) ids.add(b.childId()); });
        Map<Long, Long> owners = findByExclusiveIds(tenantId, ids).stream().collect(Collectors.toMap(
            ResourceAssociation::getExclusiveResourceId, ResourceAssociation::getPrimaryResourceId));
        ids.addAll(owners.values());
        Map<Long, ResourceEntity> entities = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(ids), batch -> resources.selectValidByIds(tenantId, Set.copyOf(batch))
            .forEach(row -> entities.put(row.getId(), row)));
        Set<Integer> parentTypes = related.stream().map(GrantBinding::parentType).collect(Collectors.toSet());
        Map<Integer, TypeDefinition> definitions = new HashMap<>();
        SqlBatches.forEach(new ArrayList<>(parentTypes), batch -> types.selectResourceTypesByValues(tenantId, Set.copyOf(batch))
            .forEach(type -> definitions.put(type.getTypeValue(), type)));
        Map<Long, Set<Long>> references = new HashMap<>();
        findByPrimaryIds(tenantId, related.stream().map(GrantBinding::parentId).filter(Objects::nonNull).collect(Collectors.toSet()))
            .stream().filter(link -> link.getSharedTypeId() != null).forEach(link -> references
                .computeIfAbsent(link.getPrimaryResourceId(), ignored -> new HashSet<>()).add(link.getSharedTypeId()));
        for (GrantBinding binding : related) {
            var rule = rules.get(binding.childType());
            var primaryType = definitions.get(binding.parentType());
            boolean valid = rule.active() && primaryType != null && Mode.parseColumn(primaryType.getAssociationMode()) == Mode.NONE
                && rule.parentTypes().contains(primaryType.getTypeCode());
            ResourceEntity primary = binding.parentId() == null ? null : entities.get(binding.parentId());
            if (binding.parentId() != null) valid &= activeSource(primary) && Objects.equals(primary.getResourceType(), binding.parentType());
            if (binding.parentId() != null && rule.mode() == Mode.SHARED)
                valid &= references.getOrDefault(binding.parentId(), Set.of()).contains(rule.id());
            if (binding.childId() != null) {
                ResourceEntity child = entities.get(binding.childId());
                valid &= child != null && Integer.valueOf(1).equals(child.getStatus()) && Objects.equals(child.getResourceType(), binding.childType());
                if (rule.mode() == Mode.EXCLUSIVE) {
                    Long ownerId = owners.get(binding.childId());
                    ResourceEntity owner = ownerId == null ? null : entities.get(ownerId);
                    valid &= activeSource(child) && activeSource(owner) && Objects.equals(owner.getResourceType(), binding.parentType())
                        && (binding.parentId() == null || binding.parentId().equals(ownerId));
                }
            }
            if (!valid) throw new BizException(AccessErrorCode.RESOURCE_ASSOCIATION_REQUIRED.getCode(), "子权限不在主资源有效归属或整类引用范围内");
        }
    }

    private ResourceAssociationDeclaration declarationOf(Long tenantId, TypeDefinition type) {
        Mode mode = Mode.parseColumn(type.getAssociationMode());
        if (mode == Mode.NONE) {
            return ResourceAssociationDeclaration.NONE;
        }
        List<String> parents = typeRelations.findParentTypeCodesByChildTypeIds(
            tenantId, Set.of(type.getId()), ResourceTypeRelation.KIND_ASSOCIATION_PARENT)
            .getOrDefault(type.getId(), List.of());
        return ResourceAssociationDeclaration.from(type, parents);
    }

    private Map<Long, ResourceAssociationDeclaration> loadDeclarations(Long tenantId, List<TypeDefinition> directory) {
        Set<Long> associatedIds = directory.stream()
            .filter(type -> Mode.parseColumn(type.getAssociationMode()) != Mode.NONE)
            .map(TypeDefinition::getId)
            .collect(Collectors.toSet());
        if (associatedIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, List<String>> parentsByChild = typeRelations.findParentTypeCodesByChildTypeIds(
            tenantId, associatedIds, ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
        Map<Long, ResourceAssociationDeclaration> result = new HashMap<>();
        for (TypeDefinition type : directory) {
            if (associatedIds.contains(type.getId())) {
                result.put(type.getId(), ResourceAssociationDeclaration.from(type, parentsByChild.getOrDefault(type.getId(), List.of())));
            }
        }
        return result;
    }

    private static boolean activeSource(ResourceEntity row) {
        return row != null && Integer.valueOf(1).equals(row.getStatus()) && row.getSourceEntityId() != null;
    }

    private static BizException invalid(String message) { return new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(), message); }
    private static BizException conflict(String message) { return new BizException(AccessErrorCode.RESOURCE_ASSOCIATION_CONFLICT.getCode(), message); }
}
