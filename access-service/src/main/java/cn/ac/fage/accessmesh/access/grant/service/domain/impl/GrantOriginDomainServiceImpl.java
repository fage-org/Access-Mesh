package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.PermissionGrantPlanDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.PermissionConstants;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@link GrantOriginDomainService} 实现（T-ACCESS-169：直接消费 {@code type_definition.grant_origin_role_id} 结构化列）。
 */
@Service
public class GrantOriginDomainServiceImpl implements GrantOriginDomainService {

    private static final Logger log = LoggerFactory.getLogger(GrantOriginDomainServiceImpl.class);

    private final TypeResolutionService typeResolutionService;
    private final SubjectDomainService subjectDomainService;
    private final RoleResourcePermissionMapper roleResourcePermissionMapper;
    private final OperationPermissionDomainService operationPermissionDomainService;
    private final PermissionGrantPlanDomainService permissionGrantPlanDomainService;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService roleResourcePermissionDomainService;

    public GrantOriginDomainServiceImpl(TypeResolutionService typeResolutionService,
                                        SubjectDomainService subjectDomainService,
                                        RoleResourcePermissionMapper roleResourcePermissionMapper,
                                        OperationPermissionDomainService operationPermissionDomainService,
                                        PermissionGrantPlanDomainService permissionGrantPlanDomainService,
                                        TypeDefinitionDomainService typeDefinitionDomainService,
                                        cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService roleResourcePermissionDomainService) {
        this.typeResolutionService = typeResolutionService;
        this.subjectDomainService = subjectDomainService;
        this.roleResourcePermissionMapper = roleResourcePermissionMapper;
        this.operationPermissionDomainService = operationPermissionDomainService;
        this.permissionGrantPlanDomainService = permissionGrantPlanDomainService;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
    }

    @Override
    public Long resolveOwnerRoleIdByBusinessKey(Long tenantId, String roleTypeCode, String roleExternalId) {
        boolean hasTypeCode = roleTypeCode != null && !roleTypeCode.isBlank();
        boolean hasExternalId = roleExternalId != null && !roleExternalId.isBlank();
        if (hasTypeCode != hasExternalId) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": ownerRoleTypeCode 与 ownerRoleExternalId 必须成对提供");
        }
        String effectiveTypeCode = hasTypeCode ? roleTypeCode.trim() : DEFAULT_OWNER_ROLE_TYPE_CODE;
        String effectiveExternalId = hasExternalId ? roleExternalId.trim() : DEFAULT_OWNER_ROLE_EXTERNAL_ID;
        if (!DEFAULT_OWNER_ROLE_TYPE_CODE.equals(effectiveTypeCode)) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage()
                    + ": 类型所有者角色类型仅接受 " + DEFAULT_OWNER_ROLE_TYPE_CODE
                    + "（功能角色）: " + effectiveTypeCode);
        }
        Long roleId = typeResolutionService.resolveRoleId(tenantId, effectiveTypeCode, effectiveExternalId, null);
        if (roleId == null) {
            throw new BizException(AccessErrorCode.ROLE_NOT_FOUND.getCode(),
                "类型授权根角色不存在: " + effectiveTypeCode + "/" + effectiveExternalId);
        }
        return requireValidEnabledBasicRole(tenantId, roleId, effectiveTypeCode + "/" + effectiveExternalId);
    }

    @Override
    public Long resolveOwnerRoleId(Long tenantId, TypeDefinition typeDef) {
        if (typeDef == null || typeDef.getGrantOriginRoleId() == null) {
            return resolveOwnerRoleIdByBusinessKey(tenantId, null, null);
        }
        Long roleId = typeDef.getGrantOriginRoleId();
        return requireValidEnabledBasicRole(tenantId, roleId, "roleId=" + roleId);
    }

    @Override
    public String resolveGrantOriginReferenceDetail(Long tenantId, Collection<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return null;
        }
        List<AbstractRole> roles = subjectDomainService.selectValidRolesByIds(
            tenantId, new LinkedHashSet<>(roleIds));
        if (roles.isEmpty()) {
            return null;
        }
        Set<Integer> roleTypeValues = roles.stream()
            .map(AbstractRole::getRoleType)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Integer, String> roleTypeCodeByValue = roleTypeValues.isEmpty() ? Map.of()
            : typeResolutionService.batchResolveTypeCodes(tenantId, "role_type", roleTypeValues);

        Map<Long, GrantOriginRole> candidateKeyById = new LinkedHashMap<>();
        Long defaultOwnerCandidateId = null;
        for (AbstractRole role : roles) {
            String roleTypeCode = roleTypeCodeByValue.get(role.getRoleType());
            String externalId = role.getExternalId();
            if (roleTypeCode == null || externalId == null) {
                continue;
            }
            GrantOriginRole key = new GrantOriginRole(roleTypeCode, externalId);
            candidateKeyById.put(role.getId(), key);
            if (DEFAULT_OWNER_ROLE_TYPE_CODE.equals(roleTypeCode)
                && DEFAULT_OWNER_ROLE_EXTERNAL_ID.equals(externalId)) {
                defaultOwnerCandidateId = role.getId();
            }
        }
        if (candidateKeyById.isEmpty()) {
            return null;
        }

        Map<GrantOriginRole, List<String>> hits = new LinkedHashMap<>();
        for (TypeDefinition type : typeDefinitionDomainService.selectByTenantAndTypeKey(
            tenantId, ResourceTypeOwnershipGuard.TYPE_KEY_RESOURCE)) {
            Long ownerRoleId = type.getGrantOriginRoleId();
            GrantOriginRole matched = ownerRoleId != null
                ? candidateKeyById.get(ownerRoleId)
                : (defaultOwnerCandidateId == null ? null : candidateKeyById.get(defaultOwnerCandidateId));
            if (matched != null) {
                hits.computeIfAbsent(matched, k -> new ArrayList<>()).add(type.getTypeCode());
            }
        }
        if (hits.isEmpty()) {
            return null;
        }
        return hits.entrySet().stream()
            .map(entry -> entry.getKey().roleTypeCode() + "/" + entry.getKey().roleExternalId()
                + " <- " + entry.getValue())
            .sorted()
            .collect(Collectors.joining("; "));
    }

    @Override
    public void seedAuthorityRootGrants(Long tenantId, Long ownerRoleId, Integer typeValue,
                                        Collection<Long> operationBits, Long operatorId) {
        if (operationBits == null || operationBits.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        List<RoleResourcePermission> grants = new ArrayList<>(operationBits.size());
        for (Long bit : operationBits) {
            if (bit == null) {
                continue;
            }
            RoleResourcePermission grant = new RoleResourcePermission();
            grant.setTenantId(tenantId);
            grant.setAbstractRoleId(ownerRoleId);
            grant.setResourceEntityId(null);
            grant.setGrantedBits(bit);
            grant.setResourceType(typeValue);
            grant.setDependOn(null);
            grant.setScopeAll(true);
            grant.setCanGrant(true);
            grant.setConditionId(null);
            grant.setGrantSource(GrantSource.AUTHORITY_ROOT.getValue());
            grant.setCreatedBy(operatorId);
            grant.setCreatedAt(now);
            grant.setUpdatedAt(now);
            grant.setDeleteFlag(0L);
            grants.add(grant);
        }
        permissionGrantPlanDomainService.seedGrants(tenantId, ownerRoleId, grants);
    }

    @Override
    public Set<Long> rematerializeAuthorityRootGrants(Long tenantId, Integer typeValue,
                                                      Long newOwnerRoleId, Long operatorId) {
        List<RoleResourcePermission> existingRoots = roleResourcePermissionMapper
            .selectValidAuthorityRootsByTypes(tenantId, Set.of(typeValue));
        Set<Long> affectedRoleIds = existingRoots.stream()
            .map(RoleResourcePermission::getAbstractRoleId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        if (!existingRoots.isEmpty()) {
            // 经授权事实门面软删：归属角色的授权版本随行回收同事务递增（T-ACCESS-171）
            roleResourcePermissionDomainService.softDeleteBatch(tenantId,
                existingRoots.stream().map(RoleResourcePermission::getId).toList(), LocalDateTime.now());
            log.info("owner migration: cleared {} AUTHORITY_ROOT row(s) of typeValue={} (affected roles: {})",
                existingRoots.size(), typeValue, affectedRoleIds);
        }
        Set<Long> operationBits = operationPermissionDomainService
            .selectByTenantAndResourceTypes(tenantId, Set.of(typeValue)).stream()
            .map(OperationPermission::getBinaryBit)
            .filter(bit -> bit != null && bit > 0)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        seedAuthorityRootGrants(tenantId, newOwnerRoleId, typeValue, operationBits, operatorId);
        return affectedRoleIds;
    }

    @Override
    public Set<Long> migrateOperationAuthorityRootGrants(Long tenantId, Long ownerRoleId, Integer typeValue,
                                                         Long fromBit, Long toBit, Long operatorId) {
        Set<Long> affectedRoleIds = softDeleteAuthorityRootsOfBit(tenantId, typeValue, fromBit);
        seedAuthorityRootGrants(tenantId, ownerRoleId, typeValue, List.of(toBit), operatorId);
        return affectedRoleIds;
    }

    @Override
    public Set<Long> removeOperationAuthorityRootGrants(Long tenantId, Map<Integer, Set<Long>> bitsByTypeValue) {
        if (bitsByTypeValue == null || bitsByTypeValue.isEmpty()) {
            return Set.of();
        }
        List<RoleResourcePermission> roots = roleResourcePermissionMapper
            .selectValidAuthorityRootsByTypes(tenantId, bitsByTypeValue.keySet()).stream()
            .filter(row -> bitsByTypeValue.getOrDefault(row.getResourceType(), Set.of())
                .contains(row.getGrantedBits()))
            .toList();
        return softDeleteAuthorityRoots(tenantId, roots);
    }

    private Long requireValidEnabledBasicRole(Long tenantId, Long roleId, String displayKey) {
        AbstractRole role = subjectDomainService.selectValidRoleById(tenantId, roleId);
        if (role == null) {
            throw new BizException(AccessErrorCode.ROLE_NOT_FOUND.getCode(),
                "类型授权根角色不存在: " + displayKey);
        }
        if (!Integer.valueOf(PermissionConstants.ENABLED_STATUS).equals(role.getStatus())) {
            throw new BizException(AccessErrorCode.ROLE_DISABLED.getCode(),
                "类型授权根角色已停用: " + displayKey);
        }
        return roleId;
    }

    private Set<Long> softDeleteAuthorityRootsOfBit(Long tenantId, Integer typeValue, Long bit) {
        List<RoleResourcePermission> roots = roleResourcePermissionMapper
            .selectValidAuthorityRootsByTypes(tenantId, Set.of(typeValue)).stream()
            .filter(row -> Objects.equals(row.getGrantedBits(), bit))
            .toList();
        return softDeleteAuthorityRoots(tenantId, roots);
    }

    private Set<Long> softDeleteAuthorityRoots(Long tenantId, List<RoleResourcePermission> roots) {
        if (roots.isEmpty()) {
            return Set.of();
        }
        roleResourcePermissionDomainService.softDeleteBatch(tenantId,
            roots.stream().map(RoleResourcePermission::getId).toList(), LocalDateTime.now());
        return roots.stream().map(RoleResourcePermission::getAbstractRoleId)
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
