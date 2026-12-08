package cn.ac.fage.accessmesh.access.type.service.impl;

import cn.ac.fage.accessmesh.access.domain.service.domain.BizDomainResourceTypeDomainService;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.JsonValidationUtils;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorUtil;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.infrastructure.util.StringUtils;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.dto.req.TypeCreateReq;
import cn.ac.fage.accessmesh.access.type.dto.req.TypeUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.resp.TypeDefinitionResp;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.ResourceTypeRelation;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.TypeDefinitionAppService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationImplicationDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceAssociationDeclaration.Mode;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeRelationDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import com.mybatisflex.core.util.UpdateEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

/**
 * 类型定义应用服务实现类（T-ACCESS-169：强约束安全元数据全面结构化至表列与 {@code resource_type_relation}）。
 */
@Service
public class TypeDefinitionAppServiceImpl implements TypeDefinitionAppService {

    private final ResourceAssociationDomainService associations;
    private final DependencyCompilationDomainService compilation;
    private final TypeDefinitionMapper typeDefinitionMapper;
    private final OperationPermissionMapper operationPermissionMapper;
    private final ResourceTypeRelationDomainService resourceTypeRelationDomainService;
    private final BizDomainResourceTypeDomainService bizDomainResourceTypeDomainService;
    private final QueryGate queryGate;
    private final ResourceTypeOwnershipGuard resourceTypeOwnershipGuard;
    private final ResourceEntityDomainService resourceEntityDomainService;
    private final LocalProjectionDomainService localProjectionDomainService;
    private final SubjectDomainService subjectDomainService;
    private final TypeResolutionService typeResolutionService;
    private final RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    private final PermissionConditionDomainService conditionDomainService;
    private final AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;
    private final ResourceApiMappingDomainService apiMappingDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;
    private final CacheService cacheService;
    private final GrantOriginDomainService grantOriginDomainService;
    private final OperationImplicationDomainService operationImplicationDomainService;

    public TypeDefinitionAppServiceImpl(TypeDefinitionMapper typeDefinitionMapper,
                                        OperationPermissionMapper operationPermissionMapper,
                                        ResourceTypeRelationDomainService resourceTypeRelationDomainService,
                                        BizDomainResourceTypeDomainService bizDomainResourceTypeDomainService,
                                        QueryGate queryGate,
                                        ResourceTypeOwnershipGuard resourceTypeOwnershipGuard,
                                        ResourceEntityDomainService resourceEntityDomainService,
                                        LocalProjectionDomainService localProjectionDomainService,
                                        SubjectDomainService subjectDomainService,
                                        TypeResolutionService typeResolutionService,
                                        RoleResourcePermissionDomainService roleResourcePermissionDomainService,
                                        PermissionConditionDomainService conditionDomainService,
                                        ResourceApiMappingDomainService apiMappingDomainService,
                                        TreeWriteLockSupport treeWriteLockSupport,
                                        CacheService cacheService,
                                        GrantOriginDomainService grantOriginDomainService,
                                        OperationImplicationDomainService operationImplicationDomainService,
                                        DependencyCompilationDomainService compilation,
                                        AutoGrantMaterializationDomainService autoGrantMaterializationDomainService,
                                        ResourceAssociationDomainService associations) {
        this.associations = associations;
        this.compilation = compilation;
        this.typeDefinitionMapper = typeDefinitionMapper;
        this.operationPermissionMapper = operationPermissionMapper;
        this.resourceTypeRelationDomainService = resourceTypeRelationDomainService;
        this.bizDomainResourceTypeDomainService = bizDomainResourceTypeDomainService;
        this.queryGate = queryGate;
        this.resourceTypeOwnershipGuard = resourceTypeOwnershipGuard;
        this.resourceEntityDomainService = resourceEntityDomainService;
        this.localProjectionDomainService = localProjectionDomainService;
        this.subjectDomainService = subjectDomainService;
        this.typeResolutionService = typeResolutionService;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
        this.conditionDomainService = conditionDomainService;
        this.autoGrantMaterializationDomainService = autoGrantMaterializationDomainService;
        this.apiMappingDomainService = apiMappingDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
        this.cacheService = cacheService;
        this.grantOriginDomainService = grantOriginDomainService;
        this.operationImplicationDomainService = operationImplicationDomainService;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public TypeDefinitionResp createType(Long tenantId, TypeCreateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION, null, OperationCode.CREATE)) {
            throw new SecurityException("Permission denied: CREATE on TYPE_DEFINITION");
        }

        if ("resource_type".equals(req.typeKey())) {
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        }

        Integer maxTypeValue = typeDefinitionMapper.selectMaxTypeValueAllRows(tenantId, req.typeKey());
        int typeValue = (maxTypeValue != null ? maxTypeValue : 0) + 1;
        if ("resource_type".equals(req.typeKey())) {
            while (ResourceTypeCode.RETIRED_TYPE_VALUES.contains(typeValue)) {
                typeValue++;
            }
        }

        String typeCode = req.typeCode();
        if (typeCode == null || typeCode.isBlank()) {
            typeCode = BusinessKeyUtil.generatedTypeCode(req.typeKey(), typeValue);
        } else {
            typeCode = typeCode.toUpperCase(Locale.ROOT);
            if (typeDefinitionMapper.selectByTypeKeyAndCode(tenantId, req.typeKey(), typeCode) != null) {
                throw new BizException(AccessErrorCode.TYPE_DEFINITION_CODE_DUPLICATE.getCode(),
                    "Type code already exists: " + typeCode);
            }
        }

        if (req.extra() != null) {
            JsonValidationUtils.validateJson(req.extra());
        }
        ResourceTypeOwnershipGuard.ValidatedDeclaration validatedDeclaration;
        List<TypeDefinition> subPermChildren;
        try {
            resourceTypeOwnershipGuard.rejectLegacySecurityKeysInExtra(req.extra());
            validatedDeclaration = resourceTypeOwnershipGuard.validateAndResolveDeclaration(
                tenantId, req.typeKey(), typeCode, false,
                req.managedMode(), req.syncSourceService(), req.associationMode(), req.associationParentTypeCodes());
            subPermChildren = resourceTypeOwnershipGuard.validateAndResolveSubPermChildren(
                tenantId, req.typeKey(), typeCode, req.subPermChildTypeCodes());
        } catch (IllegalArgumentException e) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": " + e.getMessage());
        }

        Long grantOriginRoleId = null;
        if ("resource_type".equals(req.typeKey())) {
            grantOriginRoleId = grantOriginDomainService.resolveOwnerRoleIdByBusinessKey(
                tenantId, req.ownerRoleTypeCode(), req.ownerRoleExternalId());
        } else if ((req.ownerRoleTypeCode() != null && !req.ownerRoleTypeCode().isBlank())
            || (req.ownerRoleExternalId() != null && !req.ownerRoleExternalId().isBlank())) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": ownerRoleTypeCode/ownerRoleExternalId 仅适用于 resource_type");
        }

        TypeDefinition type = new TypeDefinition();
        type.setTenantId(tenantId);
        type.setTypeKey(req.typeKey());
        type.setTypeCode(typeCode);
        type.setTypeValue(typeValue);
        type.setName(req.name());
        type.setDescription(req.description());
        type.setIsSystem(false);
        type.setSortOrder(req.sortOrder() != null ? req.sortOrder() : 0);
        type.setManagedMode(validatedDeclaration.ownership().managedMode());
        type.setSyncSourceService(validatedDeclaration.ownership().syncSourceService());
        type.setAssociationMode(validatedDeclaration.associationMode().name());
        type.setGrantOriginRoleId(grantOriginRoleId);
        type.setExtra(req.extra());
        type.setCreatedBy(operatorId);
        LocalDateTime now = LocalDateTime.now();
        type.setCreatedAt(now);
        type.setUpdatedAt(now);
        type.setDeleteFlag(0L);
        try {
            typeDefinitionMapper.insert(type);
        } catch (DataIntegrityViolationException e) {
            if (isUniqueViolationOn(e, "uk_type_definition_code")) {
                throw new BizException(AccessErrorCode.TYPE_DEFINITION_CODE_DUPLICATE.getCode(),
                    "Type code already exists: " + typeCode);
            }
            if (isUniqueViolationOn(e, "uk_type_definition_value")) {
                throw new BizException(AccessErrorCode.TYPE_DEFINITION_CODE_DUPLICATE.getCode(),
                    "类型值分配冲突（并发创建），请重试");
            }
            throw e;
        }

        if ("resource_type".equals(req.typeKey())) {
            if (!validatedDeclaration.associationParents().isEmpty()) {
                resourceTypeRelationDomainService.replaceAssociationParents(
                    tenantId, type.getId(),
                    validatedDeclaration.associationParents().stream().map(TypeDefinition::getId).toList(),
                    operatorId, now);
            }
            if (!subPermChildren.isEmpty()) {
                resourceTypeRelationDomainService.replaceSubPermChildren(
                    tenantId, type.getId(),
                    subPermChildren.stream().map(TypeDefinition::getId).toList(),
                    operatorId, now);
            }
        }

        localProjectionDomainService.upsertTypeDefinitionResource(tenantId, req.typeKey(), typeCode, req.name());
        if ("resource_type".equals(req.typeKey())) {
            List<Long> presetOperationIds = insertPresetOperations(tenantId, typeValue, operatorId, now);
            grantOriginDomainService.seedAuthorityRootGrants(
                tenantId, grantOriginRoleId, typeValue, presetOperationIds, operatorId);
            PermissionChangeContext.markRoles(tenantId, grantOriginRoleId);
        }
        evictTypeResolutionCachesAfterCommit(tenantId, req.typeKey(), typeCode, typeValue);
        return toTypeResp(tenantId, type);
    }

    private void evictTypeResolutionCachesAfterCommit(Long tenantId, String typeKey, String typeCode, Integer typeValue) {
        cacheService.evictAfterCommit(AccessCacheCatalog.TYPE_VALUE, tenantId, BusinessKeyUtil.typeValueCacheKey(typeKey, typeCode));
        if (typeValue != null) {
            cacheService.evictAfterCommit(AccessCacheCatalog.TYPE_CODE, tenantId, BusinessKeyUtil.typeCodeCacheKey(typeKey, typeValue));
        }
    }

    /**
     * 预置 CRUD 四操作并种入 UPDATE/DELETE → VIEW 的覆盖边（与 initialize_tenant_baseline 的静态类型
     * 种子同口径，T-ACCESS-172），返回四操作 ID（按 CREATE/VIEW/UPDATE/DELETE 顺序，供授权根补种）。
     * 批量插入不回填自增主键，插入后按类型与编码批量读回。
     */
    private List<Long> insertPresetOperations(Long tenantId, int typeValue, Long operatorId, LocalDateTime now) {
        String[][] preset = {
            {"CREATE", "创建"},
            {"VIEW", "查看"},
            {"UPDATE", "更新"},
            {"DELETE", "删除"}
        };
        List<OperationPermission> toInsert = new ArrayList<>(preset.length);
        for (String[] row : preset) {
            OperationPermission op = new OperationPermission();
            op.setTenantId(tenantId);
            op.setResourceType(typeValue);
            op.setCode(row[0]);
            op.setName(row[1]);
            op.setCreatedBy(operatorId);
            op.setCreatedAt(now);
            op.setUpdatedAt(now);
            op.setDeleteFlag(0L);
            toInsert.add(op);
        }
        operationPermissionMapper.insertBatch(toInsert);
        Map<String, OperationPermission> insertedByCode = new LinkedHashMap<>();
        for (OperationPermission op : operationPermissionMapper.selectByResourceTypeAndCodes(tenantId, typeValue,
            Arrays.stream(preset).map(row -> row[0]).collect(Collectors.toSet()))) {
            insertedByCode.put(op.getCode(), op);
        }
        OperationPermission view = insertedByCode.get("VIEW");
        List<OperationImplication> implications = new ArrayList<>();
        for (String writeCode : List.of("UPDATE", "DELETE")) {
            OperationPermission write = insertedByCode.get(writeCode);
            if (view == null || write == null) {
                throw new IllegalStateException("preset operation rows missing after insert: " + writeCode);
            }
            OperationImplication edge = new OperationImplication();
            edge.setTenantId(tenantId);
            edge.setResourceType(typeValue);
            edge.setParentOpId(write.getId());
            edge.setImpliedOpId(view.getId());
            edge.setCreatedAt(now);
            edge.setCreatedBy(operatorId);
            implications.add(edge);
        }
        operationImplicationDomainService.insertImplications(implications);
        return Arrays.stream(preset).map(row -> insertedByCode.get(row[0]).getId()).toList();
    }

    private boolean isUniqueViolationOn(DataIntegrityViolationException e, String constraintName) {
        Throwable cause = e;
        while (cause != null) {
            String msg = cause.getMessage();
            if (msg != null && msg.contains(constraintName)) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    @Override
    @Transactional(readOnly = true)
    public TypeDefinitionResp getType(Long tenantId, Long typeId) {
        Long operatorId = OperatorContext.getOperatorId();
        TypeDefinition type = typeDefinitionMapper.selectValidById(tenantId, typeId);
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION,
            type != null ? instanceBusinessKey(type) : null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on TYPE_DEFINITION:" + typeId);
        }
        return type != null ? toTypeResp(tenantId, type) : null;
    }

    @Override
    @Transactional(readOnly = true)
    public long countTypes(Long tenantId, String typeKey, String keyword) {
        Long operatorId = OperatorContext.getOperatorId();
        requireTypeViewPermission(tenantId, operatorId);
        return typeDefinitionMapper.countByCondition(tenantId, StringUtils.normalizeFilterParam(typeKey), StringUtils.normalizeFilterParam(keyword));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TypeDefinitionResp> listTypes(Long tenantId, String typeKey, String keyword, int offset, int limit) {
        Long operatorId = OperatorContext.getOperatorId();
        requireTypeViewPermission(tenantId, operatorId);
        List<TypeDefinition> rows = typeDefinitionMapper.selectPageByCondition(
            tenantId, StringUtils.normalizeFilterParam(typeKey), StringUtils.normalizeFilterParam(keyword), limit, offset);
        return toTypeRespList(tenantId, rows);
    }

    private void requireTypeViewPermission(Long tenantId, Long operatorId) {
        if (queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION,
            null, OperationCode.VIEW)) {
            return;
        }
        Set<String> codes = typeDefinitionMapper.selectValidByTenant(tenantId).stream()
            .map(this::instanceBusinessKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> denied = queryGate.getDeniedResourceCodes(tenantId, operatorId,
            ResourceTypeCode.TYPE_DEFINITION, codes, OperationCode.VIEW);
        if (codes.isEmpty() || denied.size() >= codes.size()) {
            throw new SecurityException("Permission denied: VIEW on TYPE_DEFINITION");
        }
    }

    private String instanceBusinessKey(TypeDefinition type) {
        return BusinessKeyUtil.typeInstanceBusinessKey(type.getTypeKey(), type.getTypeCode());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public TypeDefinitionResp updateType(Long tenantId, TypeUpdateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        TypeDefinition type = typeDefinitionMapper.selectValidById(tenantId, req.typeId());
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION,
            type != null ? instanceBusinessKey(type) : null, OperationCode.MANAGE)) {
            throw new SecurityException("Permission denied: MANAGE on TYPE_DEFINITION:" + req.typeId());
        }
        if (type == null) {
            throw new BizException(AccessErrorCode.TYPE_DEFINITION_NOT_FOUND.getCode(), "Type not found: " + req.typeId());
        }
        if ("resource_type".equals(type.getTypeKey())) {
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        }
        type = typeDefinitionMapper.selectValidByIdForUpdate(tenantId, req.typeId());
        if (type == null) {
            throw new BizException(AccessErrorCode.TYPE_DEFINITION_NOT_FOUND.getCode(), "Type not found: " + req.typeId());
        }

        boolean extraClear = Boolean.TRUE.equals(req.extraClear());
        if (req.extra() != null && extraClear) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": extra 与 extraClear 不能同时提供");
        }
        if (req.extra() != null) {
            JsonValidationUtils.validateJson(req.extra());
        }

        // 计算本次更新后的目标强类型声明（未传字段沿用当前值）
        ResourceTypeOwnershipGuard.Ownership previousOwnership = resourceTypeOwnershipGuard.ownershipOf(type);
        List<String> currentAssociationParents = "resource_type".equals(type.getTypeKey())
            ? resourceTypeRelationDomainService.findParentTypeCodesByChildTypeIds(
                tenantId, Set.of(type.getId()), ResourceTypeRelation.KIND_ASSOCIATION_PARENT)
                .getOrDefault(type.getId(), List.of())
            : List.of();
        ResourceAssociationDeclaration oldAssociation = ResourceAssociationDeclaration.from(type, currentAssociationParents);

        String targetManagedMode = req.managedMode() != null ? req.managedMode() : previousOwnership.managedMode();
        String targetSyncSource;
        if (req.syncSourceService() != null) {
            targetSyncSource = req.syncSourceService();
        } else if (req.managedMode() != null && ResourceTypeOwnershipGuard.MODE_MANAGED.equalsIgnoreCase(req.managedMode().trim())) {
            targetSyncSource = null;
        } else {
            targetSyncSource = previousOwnership.syncSourceService();
        }

        String targetAssociationMode = req.associationMode() != null
            ? req.associationMode()
            : oldAssociation.mode().name();
        List<String> targetAssociationParents;
        if (req.associationParentTypeCodes() != null) {
            targetAssociationParents = req.associationParentTypeCodes();
        } else if (req.associationMode() != null && Mode.NONE.name().equalsIgnoreCase(req.associationMode().trim())) {
            targetAssociationParents = List.of();
        } else {
            targetAssociationParents = currentAssociationParents;
        }

        boolean declarationTouched = req.managedMode() != null || req.syncSourceService() != null
            || req.associationMode() != null || req.associationParentTypeCodes() != null;
        String candidateMode = targetManagedMode == null || targetManagedMode.isBlank()
            ? ResourceTypeOwnershipGuard.MODE_MANAGED
            : targetManagedMode.trim().toUpperCase(Locale.ROOT);
        boolean ownershipUnchanged = ResourceTypeOwnershipGuard.MODE_SYNC.equals(candidateMode)
            && ResourceTypeOwnershipGuard.MODE_SYNC.equals(previousOwnership.managedMode())
            && Objects.equals(previousOwnership.syncSourceService(), targetSyncSource);

        ResourceTypeOwnershipGuard.ValidatedDeclaration validatedDeclaration;
        List<TypeDefinition> newSubPermChildren = null;
        try {
            resourceTypeOwnershipGuard.rejectLegacySecurityKeysInExtra(req.extra());
            validatedDeclaration = resourceTypeOwnershipGuard.validateAndResolveDeclaration(
                tenantId, type.getTypeKey(), type.getTypeCode(), Boolean.TRUE.equals(type.getIsSystem()),
                targetManagedMode, targetSyncSource, targetAssociationMode, targetAssociationParents,
                !ownershipUnchanged);
            if (req.subPermChildTypeCodes() != null) {
                newSubPermChildren = resourceTypeOwnershipGuard.validateAndResolveSubPermChildren(
                    tenantId, type.getTypeKey(), type.getTypeCode(), req.subPermChildTypeCodes());
            }
        } catch (IllegalArgumentException e) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": " + e.getMessage());
        }

        ResourceAssociationDeclaration newAssociation = validatedDeclaration.toAssociationDeclaration();
        resourceTypeOwnershipGuard.rejectIfDeclarationChangeBlocked(
            tenantId, type, validatedDeclaration.ownership(), oldAssociation, newAssociation);
        if ("resource_type".equals(type.getTypeKey()) && declarationTouched) {
            associations.assertTypeChangeAllowed(tenantId, type.getId(), validatedDeclaration.ownership(), newAssociation);
        }

        // 所有者角色变更判定（仅自定义 resource_type 允许）
        boolean hasOwnerType = req.ownerRoleTypeCode() != null && !req.ownerRoleTypeCode().isBlank();
        boolean hasOwnerExt = req.ownerRoleExternalId() != null && !req.ownerRoleExternalId().isBlank();
        if (hasOwnerType != hasOwnerExt) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": ownerRoleTypeCode 与 ownerRoleExternalId 必须成对提供");
        }
        Long grantOriginMigrationTarget = null;
        if (hasOwnerType) {
            boolean customResourceType = "resource_type".equals(type.getTypeKey()) && !Boolean.TRUE.equals(type.getIsSystem());
            if (!customResourceType) {
                throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                    AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": 仅自定义 resource_type 类型可变更所有者角色");
            }
            Long resolvedRoleId = grantOriginDomainService.resolveOwnerRoleIdByBusinessKey(
                tenantId, req.ownerRoleTypeCode(), req.ownerRoleExternalId());
            if (!Objects.equals(resolvedRoleId, type.getGrantOriginRoleId())) {
                grantOriginMigrationTarget = resolvedRoleId;
                type.setGrantOriginRoleId(resolvedRoleId);
            }
        }

        if (req.name() != null) type.setName(req.name());
        boolean descriptionClear = Boolean.TRUE.equals(req.descriptionClear());
        if (descriptionClear) {
            type.setDescription(null);
        } else if (req.description() != null) {
            type.setDescription(req.description());
        }
        if (req.sortOrder() != null) type.setSortOrder(req.sortOrder());
        if (extraClear) {
            type.setExtra(null);
        } else if (req.extra() != null) {
            type.setExtra(req.extra());
        }

        type.setManagedMode(validatedDeclaration.ownership().managedMode());
        type.setSyncSourceService(validatedDeclaration.ownership().syncSourceService());
        type.setAssociationMode(validatedDeclaration.associationMode().name());
        LocalDateTime now = LocalDateTime.now();
        type.setUpdatedAt(now);

        TypeDefinition patch = UpdateEntity.of(TypeDefinition.class);
        patch.setId(type.getId());
        if (req.name() != null) patch.setName(type.getName());
        if (descriptionClear || req.description() != null) patch.setDescription(type.getDescription());
        if (req.sortOrder() != null) patch.setSortOrder(type.getSortOrder());
        if (extraClear || req.extra() != null) patch.setExtra(type.getExtra());
        if (declarationTouched) {
            patch.setManagedMode(type.getManagedMode());
            patch.setSyncSourceService(type.getSyncSourceService());
            patch.setAssociationMode(type.getAssociationMode());
        }
        if (grantOriginMigrationTarget != null) {
            patch.setGrantOriginRoleId(grantOriginMigrationTarget);
        }
        patch.setUpdatedAt(now);
        typeDefinitionMapper.update(patch);

        if ("resource_type".equals(type.getTypeKey())) {
            if (!oldAssociation.equals(newAssociation)) {
                resourceTypeRelationDomainService.replaceAssociationParents(
                    tenantId, type.getId(),
                    validatedDeclaration.associationParents().stream().map(TypeDefinition::getId).toList(),
                    operatorId, now);
            }
            if (newSubPermChildren != null) {
                resourceTypeRelationDomainService.replaceSubPermChildren(
                    tenantId, type.getId(),
                    newSubPermChildren.stream().map(TypeDefinition::getId).toList(),
                    operatorId, now);
            }
            if (!previousOwnership.equals(validatedDeclaration.ownership())) {
                Set<Long> affectedEntities = compilation.typesChanged(tenantId, Set.of(type.getTypeCode()), false, now);
                Set<Long> changedRoles = autoGrantMaterializationDomainService.recomputeByResourceEntities(tenantId, affectedEntities);
                PermissionChangeContext.markRoles(tenantId, changedRoles);
            }
        }

        if (grantOriginMigrationTarget != null) {
            Set<Long> affectedOldOwnerRoleIds = grantOriginDomainService.rematerializeAuthorityRootGrants(
                tenantId, type.getTypeValue(), grantOriginMigrationTarget, operatorId);
            PermissionChangeContext.markRoles(tenantId, affectedOldOwnerRoleIds);
            PermissionChangeContext.markRoles(tenantId, grantOriginMigrationTarget);
        }
        if (req.name() != null) {
            localProjectionDomainService.upsertTypeDefinitionResource(
                tenantId, type.getTypeKey(), type.getTypeCode(), req.name());
        }
        return toTypeResp(tenantId, type);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void deleteTypesByIds(Long tenantId, List<Long> ids, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (ids == null || ids.isEmpty()) {
            return;
        }

        Set<Long> validInputIds = ids.stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        if (validInputIds.isEmpty()) {
            return;
        }

        List<TypeDefinition> entities = typeDefinitionMapper.selectValidByIds(tenantId, validInputIds);
        if (entities.isEmpty()) {
            if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION,
                null, OperationCode.MANAGE)) {
                throw new SecurityException("Permission denied: MANAGE on TYPE_DEFINITION:" + validInputIds);
            }
            return;
        }
        Set<String> keys = entities.stream()
            .map(this::instanceBusinessKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<String> deniedKeys = queryGate.getDeniedResourceCodes(
            tenantId, operatorId, ResourceTypeCode.TYPE_DEFINITION, keys, OperationCode.MANAGE);
        if (!deniedKeys.isEmpty()) {
            throw new SecurityException("Permission denied: MANAGE on TYPE_DEFINITION:" + deniedKeys);
        }

        boolean containsRoleType = entities.stream().anyMatch(e -> "role_type".equals(e.getTypeKey()));
        if (containsRoleType) {
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.ABSTRACT_ROLE);
        }
        // RESOURCE_ENTITY 对全部类型键统一持有（T-ACCESS-171）：类型删除的 TYPE_DEFINITION 投影级联会经授权
        // 事实门面软删授权行并递增角色授权版本，隶属该锁域——此前只有含 resource_type 的批删取这把锁，
        // 纯 user_type/role_type 删除不取，与授权写入口（apply-grant-plan）不互斥。含 role_type 时保持
        // ABSTRACT_ROLE → RESOURCE_ENTITY 的全序；取锁后重读
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        entities = typeDefinitionMapper.selectValidByIds(tenantId, validInputIds);
        if (entities.isEmpty()) {
            return;
        }

        Set<Long> validIds = entities.stream()
            .filter(e -> !Boolean.TRUE.equals(e.getIsSystem()))
            .map(TypeDefinition::getId)
            .collect(Collectors.toSet());

        if (validIds.isEmpty()) {
            return;
        }

        List<TypeDefinition> deletableResourceTypes = entities.stream()
            .filter(e -> validIds.contains(e.getId()) && "resource_type".equals(e.getTypeKey()))
            .toList();
        Set<Integer> deletableTypeValues = deletableResourceTypes.stream()
            .map(TypeDefinition::getTypeValue)
            .collect(Collectors.toSet());
        Set<Long> deletableResourceTypeIds = deletableResourceTypes.stream()
            .map(TypeDefinition::getId)
            .collect(Collectors.toSet());
        if (!deletableResourceTypes.isEmpty()) {
            associations.assertTypesDeletable(tenantId, deletableResourceTypeIds);
            Set<Integer> typesWithRows = resourceEntityDomainService.findTypesWithValidRows(tenantId, deletableTypeValues);
            List<String> conflictCodes = deletableResourceTypes.stream()
                .filter(t -> typesWithRows.contains(t.getTypeValue()))
                .map(TypeDefinition::getTypeCode)
                .toList();
            if (!conflictCodes.isEmpty()) {
                throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                    "类型下存在有效资源行，不可删除: " + String.join(", ", conflictCodes));
            }
        }

        rejectIfSubjectTypeReferenced(tenantId, entities, validIds, "user_type", "用户行",
            subjectDomainService::findUserTypesWithValidRows);
        rejectIfSubjectTypeReferenced(tenantId, entities, validIds, "role_type", "角色行",
            subjectDomainService::findRoleTypesWithValidRows);

        Set<String> deletableKeys = entities.stream()
            .filter(e -> validIds.contains(e.getId()))
            .map(this::instanceBusinessKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        List<Long> projectionIds = localProjectionDomainService.findTypeDefinitionResourceIds(tenantId, deletableKeys);

        List<ResourceApiMapping> deadProjectionMappings = List.of();
        if (!projectionIds.isEmpty()) {
            deadProjectionMappings = apiMappingDomainService.selectByResourceEntityIds(
                tenantId, new HashSet<>(projectionIds));
            Set<String> affectedServiceCodes = deadProjectionMappings.stream()
                .map(ResourceApiMapping::getServiceCode)
                .filter(code -> code != null && !code.isBlank())
                .collect(Collectors.toSet());
            if (!affectedServiceCodes.isEmpty()) {
                PermissionChangeContext.markServiceCodes(tenantId, affectedServiceCodes);
            }
        }

        Set<Long> cascadeConditionIds = new LinkedHashSet<>();
        LocalDateTime now = LocalDateTime.now();
        typeDefinitionMapper.softDeleteBatch(tenantId, new ArrayList<>(validIds), now);
        if (!deletableResourceTypeIds.isEmpty()) {
            resourceTypeRelationDomainService.deleteByTypeIds(tenantId, deletableResourceTypeIds);
            bizDomainResourceTypeDomainService.deleteByResourceTypeIds(tenantId, deletableResourceTypeIds);
        }
        if (!projectionIds.isEmpty()) {
            if (!deadProjectionMappings.isEmpty()) {
                apiMappingDomainService.softDeleteWithResources(tenantId, deadProjectionMappings, now);
            }
            resourceEntityDomainService.softDeleteBatch(tenantId, projectionIds, now);
            // 复用授权事实门面统一回收投影行授权：含 depend_on 子权限展开、受影响角色、内联条件与行数守卫
            RoleResourcePermissionDomainService.GrantRecycleResult recycled =
                roleResourcePermissionDomainService.recycleGrantsOnResources(tenantId, projectionIds);
            if (recycled != null) {
                if (!recycled.holderRoleIds().isEmpty()) {
                    PermissionChangeContext.markRoles(tenantId, recycled.holderRoleIds());
                }
                cascadeConditionIds.addAll(recycled.conditionIds());
            }
        }
        if (!deletableResourceTypes.isEmpty()) {
            List<Long> operationIds = operationPermissionMapper
                .selectByTenantAndResourceTypes(tenantId, deletableTypeValues).stream()
                .map(OperationPermission::getId)
                .toList();
            if (!operationIds.isEmpty()) {
                apiMappingDomainService.assertOperationsUnreferenced(tenantId, new HashSet<>(operationIds));
                operationPermissionMapper.softDeleteBatch(tenantId, operationIds, now);
                // 两端操作随类型下线：蕴含边物理删除（引用守卫只放行映射已解绑的类型级删除）
                operationImplicationDomainService.removeByResourceTypes(tenantId, new HashSet<>(deletableTypeValues));
            }
            Set<Long> typeGrantRoleIds = roleResourcePermissionDomainService.selectRoleIdsByResourceTypes(tenantId, deletableTypeValues);
            if (!typeGrantRoleIds.isEmpty()) {
                PermissionChangeContext.markRoles(tenantId, typeGrantRoleIds);
            }
            List<Long> directTypeGrantPermIds = roleResourcePermissionDomainService
                .selectValidPermIdsByResourceTypes(tenantId, deletableTypeValues);
            if (!directTypeGrantPermIds.isEmpty()) {
                // 展开跨类型 depend_on 子权限一并软删，防父授权删后留下孤儿自动子授权
                Set<Long> expandedPermIds = new LinkedHashSet<>(directTypeGrantPermIds);
                expandedPermIds.addAll(roleResourcePermissionDomainService
                    .selectValidChildPermIdsByDependOnIds(tenantId, directTypeGrantPermIds));
                List<Long> typeGrantPermIds = new ArrayList<>(expandedPermIds);
                SqlBatches.forEach(typeGrantPermIds, batch ->
                    cascadeConditionIds.addAll(roleResourcePermissionDomainService.selectConditionIdsByPermIds(tenantId, batch)));
                roleResourcePermissionDomainService.softDeleteBatch(tenantId, typeGrantPermIds, now);
            }
        }
        Set<Long> typeDeleteAffectedEntities = compilation.typesChanged(tenantId, entities.stream()
            .filter(t -> validIds.contains(t.getId()) && "resource_type".equals(t.getTypeKey()))
            .map(TypeDefinition::getTypeCode).collect(Collectors.toSet()), true, now);
        Set<Long> autoDepChangedRoles = autoGrantMaterializationDomainService.recomputeByResourceEntities(tenantId, typeDeleteAffectedEntities);
        PermissionChangeContext.markRoles(tenantId, autoDepChangedRoles);
        if (!cascadeConditionIds.isEmpty()) {
            conditionDomainService.recycleOrphanInlineConditions(tenantId, cascadeConditionIds);
        }
        Set<String> valueCacheKeys = new LinkedHashSet<>();
        Set<String> codeCacheKeys = new LinkedHashSet<>();
        for (TypeDefinition deleted : entities) {
            if (validIds.contains(deleted.getId())) {
                valueCacheKeys.add(BusinessKeyUtil.typeValueCacheKey(deleted.getTypeKey(), deleted.getTypeCode()));
                if (deleted.getTypeValue() != null) {
                    codeCacheKeys.add(BusinessKeyUtil.typeCodeCacheKey(deleted.getTypeKey(), deleted.getTypeValue()));
                }
            }
        }
        cacheService.evictBatchAfterCommit(AccessCacheCatalog.TYPE_VALUE, tenantId, valueCacheKeys);
        cacheService.evictBatchAfterCommit(AccessCacheCatalog.TYPE_CODE, tenantId, codeCacheKeys);
    }

    private void rejectIfSubjectTypeReferenced(Long tenantId, List<TypeDefinition> entities, Set<Long> validIds,
                                               String typeKey, String rowLabel, BiFunction<Long, Set<Integer>, Set<Integer>> typesWithValidRows) {
        List<TypeDefinition> deletable = entities.stream()
            .filter(e -> validIds.contains(e.getId()) && typeKey.equals(e.getTypeKey()))
            .toList();
        if (deletable.isEmpty()) {
            return;
        }
        Set<Integer> typeValues = deletable.stream()
            .map(TypeDefinition::getTypeValue)
            .collect(Collectors.toSet());
        Set<Integer> typesWithRows = typesWithValidRows.apply(tenantId, typeValues);
        List<String> conflictCodes = deletable.stream()
            .filter(t -> typesWithRows.contains(t.getTypeValue()))
            .map(TypeDefinition::getTypeCode)
            .toList();
        if (!conflictCodes.isEmpty()) {
            throw new BizException(AccessErrorCode.TYPE_OWNERSHIP_CHANGE_CONFLICT.getCode(),
                "类型下存在有效" + rowLabel + "，不可删除: " + String.join(", ", conflictCodes));
        }
    }

    private TypeDefinitionResp toTypeResp(Long tenantId, TypeDefinition type) {
        return toTypeRespList(tenantId, List.of(type)).getFirst();
    }

    private List<TypeDefinitionResp> toTypeRespList(Long tenantId, List<TypeDefinition> types) {
        if (types.isEmpty()) {
            return List.of();
        }
        Set<Long> resourceTypeIds = types.stream()
            .filter(t -> "resource_type".equals(t.getTypeKey()) && t.getId() != null)
            .map(TypeDefinition::getId)
            .collect(Collectors.toSet());
        Map<Long, List<String>> assocParentsByChild = resourceTypeIds.isEmpty() ? Map.of()
            : resourceTypeRelationDomainService.findParentTypeCodesByChildTypeIds(
                tenantId, resourceTypeIds, ResourceTypeRelation.KIND_ASSOCIATION_PARENT);
        Map<Long, List<String>> subPermChildrenByParent = resourceTypeIds.isEmpty() ? Map.of()
            : resourceTypeRelationDomainService.findChildTypeCodesByParentTypeIds(
                tenantId, resourceTypeIds, ResourceTypeRelation.KIND_SUB_PERM_CHILD);

        Set<Long> ownerRoleIds = types.stream()
            .map(TypeDefinition::getGrantOriginRoleId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, AbstractRole> ownerRolesById = new HashMap<>();
        Map<Integer, String> roleTypeCodeByValue = Map.of();
        if (!ownerRoleIds.isEmpty()) {
            List<AbstractRole> roles = subjectDomainService.selectValidRolesByIds(tenantId, ownerRoleIds);
            roles.forEach(r -> ownerRolesById.put(r.getId(), r));
            Set<Integer> roleTypeValues = roles.stream()
                .map(AbstractRole::getRoleType)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
            if (!roleTypeValues.isEmpty()) {
                roleTypeCodeByValue = typeResolutionService.batchResolveTypeCodes(tenantId, "role_type", roleTypeValues);
            }
        }

        Map<Integer, String> finalRoleTypeCodes = roleTypeCodeByValue;
        return types.stream().map(t -> {
            AbstractRole ownerRole = t.getGrantOriginRoleId() == null ? null : ownerRolesById.get(t.getGrantOriginRoleId());
            String ownerRoleTypeCode = ownerRole == null ? null : finalRoleTypeCodes.get(ownerRole.getRoleType());
            String ownerRoleExternalId = ownerRole == null ? null : ownerRole.getExternalId();
            String managedMode = t.getManagedMode() == null || t.getManagedMode().isBlank()
                ? ResourceTypeOwnershipGuard.MODE_MANAGED : t.getManagedMode();
            String assocMode = t.getAssociationMode() == null || t.getAssociationMode().isBlank()
                ? Mode.NONE.name() : t.getAssociationMode();
            List<String> assocParents = t.getId() == null ? List.of() : assocParentsByChild.getOrDefault(t.getId(), List.of());
            List<String> subPermChildren = t.getId() == null ? List.of() : subPermChildrenByParent.getOrDefault(t.getId(), List.of());
            return new TypeDefinitionResp(
                t.getId(),
                t.getTenantId(),
                t.getTypeKey(),
                t.getTypeCode(),
                t.getTypeValue(),
                t.getName(),
                t.getDescription(),
                t.getIsSystem(),
                t.getSortOrder(),
                t.getExtra(),
                t.getCreatedAt(),
                managedMode,
                t.getSyncSourceService(),
                assocMode,
                assocParents,
                subPermChildren,
                t.getGrantOriginRoleId(),
                ownerRoleTypeCode,
                ownerRoleExternalId
            );
        }).toList();
    }
}
