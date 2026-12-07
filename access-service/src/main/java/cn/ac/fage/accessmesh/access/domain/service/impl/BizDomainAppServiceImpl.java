package cn.ac.fage.accessmesh.access.domain.service.impl;

import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainCreateReq;
import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainUpdateReq;
import cn.ac.fage.accessmesh.access.domain.dto.resp.BizDomainResp;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.domain.service.BizDomainAppService;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorUtil;
import cn.ac.fage.accessmesh.access.infrastructure.util.StringUtils;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import com.mybatisflex.core.util.UpdateEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 业务域应用服务实现类（T-ACCESS-169：以 {@code biz_domain.classification_declared} 与
 * {@code biz_domain_resource_type} 取代原 {@code domain_config(CLASSIFY)}）。
 */
@Service
public class BizDomainAppServiceImpl implements BizDomainAppService {

    private final BizDomainMapper bizDomainMapper;
    private final BizDomainResourceTypeMapper bizDomainResourceTypeMapper;
    private final TypeDefinitionDomainService typeDefinitionDomainService;
    private final TreeWriteLockSupport treeWriteLockSupport;
    private final QueryGate queryGate;

    public BizDomainAppServiceImpl(BizDomainMapper bizDomainMapper,
                                   BizDomainResourceTypeMapper bizDomainResourceTypeMapper,
                                   TypeDefinitionDomainService typeDefinitionDomainService,
                                   TreeWriteLockSupport treeWriteLockSupport,
                                   QueryGate queryGate) {
        this.bizDomainMapper = bizDomainMapper;
        this.bizDomainResourceTypeMapper = bizDomainResourceTypeMapper;
        this.typeDefinitionDomainService = typeDefinitionDomainService;
        this.treeWriteLockSupport = treeWriteLockSupport;
        this.queryGate = queryGate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BizDomainResp createBizDomain(Long tenantId, BizDomainCreateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.SYSTEM_CONFIG, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to create biz domain");
        }

        ClassificationPlan plan = resolveClassificationPlan(req.classificationDeclared(), req.resourceTypeCodes(), false);
        if (plan.touched() && !plan.normalizedCodes().isEmpty()) {
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        }

        if (bizDomainMapper.selectByCode(tenantId, req.code()) != null) {
            throw new BizException(AccessErrorCode.DOMAIN_CODE_DUPLICATE.getCode(),
                "Biz domain code already exists: " + req.code());
        }

        boolean global = Boolean.TRUE.equals(req.global());
        if (global && bizDomainMapper.selectGlobalByTenant(tenantId) != null) {
            throw new BizException(AccessErrorCode.DOMAIN_GLOBAL_EXISTS.getCode(),
                "Global biz domain already exists (one per tenant), cannot create: " + req.code());
        }

        List<TypeDefinition> resolvedTypes = plan.touched()
            ? resolveValidResourceTypes(tenantId, plan.normalizedCodes())
            : List.of();

        BizDomain domain = new BizDomain();
        domain.setTenantId(tenantId);
        domain.setCode(req.code());
        domain.setName(req.name());
        domain.setDescription(req.description());
        domain.setGlobal(global);
        domain.setClassificationDeclared(plan.declared());
        domain.setCreatedBy(operatorId);
        LocalDateTime now = LocalDateTime.now();
        domain.setCreatedAt(now);
        domain.setUpdatedAt(now);
        domain.setDeleteFlag(0L);
        try {
            bizDomainMapper.insert(domain);
        } catch (DataIntegrityViolationException e) {
            if (isUniqueViolationOn(e, "\"uk_biz_domain\"")) {
                throw new BizException(AccessErrorCode.DOMAIN_CODE_DUPLICATE.getCode(),
                    "Biz domain code already exists: " + req.code());
            }
            if (isUniqueViolationOn(e, "\"uk_biz_domain_global\"")) {
                throw new BizException(AccessErrorCode.DOMAIN_GLOBAL_EXISTS.getCode(),
                    "Global biz domain already exists (one per tenant), cannot create: " + req.code());
            }
            throw e;
        }
        if (!resolvedTypes.isEmpty()) {
            replaceDomainResourceTypes(tenantId, domain.getId(), resolvedTypes, operatorId, now);
        }
        return toBizDomainResp(tenantId, domain);
    }

    @Override
    @Transactional(readOnly = true)
    public BizDomainResp getBizDomain(Long tenantId, String domainCode) {
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.DOMAIN, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on DOMAIN");
        }

        BizDomain domain = bizDomainMapper.selectByCode(tenantId, domainCode);
        return domain != null ? toBizDomainResp(tenantId, domain) : null;
    }

    @Override
    @Transactional(readOnly = true)
    public long countBizDomains(Long tenantId, String keyword) {
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.DOMAIN, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on DOMAIN");
        }
        return bizDomainMapper.countByCondition(tenantId, StringUtils.normalizeFilterParam(keyword));
    }

    @Override
    @Transactional(readOnly = true)
    public List<BizDomainResp> listBizDomains(Long tenantId, String keyword, int offset, int limit) {
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.DOMAIN, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on DOMAIN");
        }

        List<BizDomain> rows = bizDomainMapper.selectPageByCondition(
            tenantId, StringUtils.normalizeFilterParam(keyword), limit, offset);
        return toBizDomainRespList(tenantId, rows);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BizDomainResp updateBizDomain(Long tenantId, BizDomainUpdateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.SYSTEM_CONFIG, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to update biz domain");
        }

        ClassificationPlan plan = resolveClassificationPlan(req.classificationDeclared(), req.resourceTypeCodes(), true);
        if (plan.touched()) {
            // Redis 事务锁先于 PG 行锁，保证与类型删除互斥且不反向等锁
            treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        }

        BizDomain domain = bizDomainMapper.selectByCodeForUpdate(tenantId, req.domainCode());
        if (domain == null) {
            throw new BizException(AccessErrorCode.DOMAIN_NOT_FOUND.getCode(), "BizDomain not found: " + req.domainCode());
        }

        List<TypeDefinition> resolvedTypes = plan.touched()
            ? resolveValidResourceTypes(tenantId, plan.normalizedCodes())
            : List.of();

        if (req.name() != null) domain.setName(req.name());
        if (req.description() != null) domain.setDescription(req.description());
        if (plan.touched()) {
            domain.setClassificationDeclared(plan.declared());
        }
        LocalDateTime now = LocalDateTime.now();
        domain.setUpdatedAt(now);

        BizDomain patch = UpdateEntity.of(BizDomain.class);
        patch.setId(domain.getId());
        if (req.name() != null) patch.setName(domain.getName());
        if (req.description() != null) patch.setDescription(domain.getDescription());
        if (plan.touched()) patch.setClassificationDeclared(domain.getClassificationDeclared());
        patch.setUpdatedAt(now);
        bizDomainMapper.update(patch);

        if (plan.touched()) {
            replaceDomainResourceTypes(tenantId, domain.getId(), resolvedTypes, operatorId, now);
        }
        return toBizDomainResp(tenantId, domain);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteBizDomainsByIds(Long tenantId, List<Long> ids, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.SYSTEM_CONFIG, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to delete biz domains");
        }

        if (ids == null || ids.isEmpty()) {
            return;
        }

        Set<Long> validInputIds = ids.stream()
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());

        if (validInputIds.isEmpty()) {
            return;
        }

        List<BizDomain> entities = bizDomainMapper.selectValidByIdsForUpdate(tenantId, validInputIds);
        if (entities.isEmpty()) {
            return;
        }

        List<String> globalCodes = entities.stream()
            .filter(d -> Boolean.TRUE.equals(d.getGlobal()))
            .map(BizDomain::getCode)
            .toList();
        if (!globalCodes.isEmpty()) {
            throw new BizException(AccessErrorCode.DOMAIN_DELETE_CONFLICT.getCode(),
                "Global biz domain cannot be deleted: " + String.join(",", globalCodes));
        }

        Set<Long> validIds = entities.stream()
            .map(BizDomain::getId)
            .collect(Collectors.toSet());
        List<BizDomainResourceType> referencedMappings = bizDomainResourceTypeMapper.selectByDomainIds(tenantId, validIds);
        if (!referencedMappings.isEmpty()) {
            Set<Long> referencedDomainIds = referencedMappings.stream()
                .map(BizDomainResourceType::getBizDomainId)
                .collect(Collectors.toSet());
            String referencedDomainCodes = entities.stream()
                .filter(d -> referencedDomainIds.contains(d.getId()))
                .map(BizDomain::getCode)
                .sorted()
                .collect(Collectors.joining(","));
            throw new BizException(AccessErrorCode.DOMAIN_DELETE_CONFLICT.getCode(),
                "Biz domain still has classified resource types, clear them first: " + referencedDomainCodes);
        }

        LocalDateTime now = LocalDateTime.now();
        bizDomainMapper.softDeleteBatch(tenantId, new ArrayList<>(validIds), now);
    }

    private record ClassificationPlan(boolean touched, boolean declared, Set<String> normalizedCodes) {}

    private ClassificationPlan resolveClassificationPlan(Boolean classificationDeclared,
                                                         List<String> resourceTypeCodes,
                                                         boolean isUpdate) {
        if (classificationDeclared == null && resourceTypeCodes == null) {
            return new ClassificationPlan(false, false, Set.of());
        }
        if (isUpdate && Boolean.TRUE.equals(classificationDeclared) && resourceTypeCodes == null) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage()
                    + ": update 时 classificationDeclared=true 必须显式提供 resourceTypeCodes（清空请传空数组 []）");
        }
        Set<String> normalized;
        try {
            normalized = ResourceTypeOwnershipGuard.normalizeResourceTypeCodes(resourceTypeCodes, "resourceTypeCodes");
        } catch (IllegalArgumentException e) {
            throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                AccessErrorCode.PERM_INVALID_PARAM.getMessage() + ": " + e.getMessage());
        }
        if (Boolean.FALSE.equals(classificationDeclared)) {
            if (!normalized.isEmpty()) {
                throw new BizException(AccessErrorCode.PERM_INVALID_PARAM.getCode(),
                    AccessErrorCode.PERM_INVALID_PARAM.getMessage()
                        + ": classificationDeclared=false 时不允许同时提供非空 resourceTypeCodes");
            }
            return new ClassificationPlan(true, false, Set.of());
        }
        // classificationDeclared=true 或显式传入 resourceTypeCodes（含空数组 []）：标记为已声明
        return new ClassificationPlan(true, true, normalized);
    }

    private List<TypeDefinition> resolveValidResourceTypes(Long tenantId, Set<String> normalizedCodes) {
        if (normalizedCodes.isEmpty()) {
            return List.of();
        }
        List<TypeDefinition> types = typeDefinitionDomainService.selectResourceTypesByCodes(tenantId, normalizedCodes);
        if (types.size() != normalizedCodes.size()) {
            Set<String> found = types.stream()
                .map(TypeDefinition::getTypeCode)
                .filter(Objects::nonNull)
                .map(c -> c.toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
            List<String> missing = normalizedCodes.stream().filter(c -> !found.contains(c)).toList();
            throw new BizException(AccessErrorCode.RESOURCE_TYPE_NOT_FOUND.getCode(),
                "资源类型不存在: " + String.join(", ", missing));
        }
        return types;
    }

    private void replaceDomainResourceTypes(Long tenantId, Long bizDomainId, List<TypeDefinition> resolvedTypes,
                                            Long operatorId, LocalDateTime now) {
        bizDomainResourceTypeMapper.deleteByDomainId(tenantId, bizDomainId);
        if (resolvedTypes.isEmpty()) {
            return;
        }
        List<BizDomainResourceType> rows = new ArrayList<>(resolvedTypes.size());
        for (TypeDefinition type : resolvedTypes) {
            BizDomainResourceType row = new BizDomainResourceType();
            row.setTenantId(tenantId);
            row.setBizDomainId(bizDomainId);
            row.setResourceTypeId(type.getId());
            row.setCreatedBy(operatorId);
            row.setCreatedAt(now);
            rows.add(row);
        }
        bizDomainResourceTypeMapper.insertMappings(rows);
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

    private BizDomainResp toBizDomainResp(Long tenantId, BizDomain domain) {
        return toBizDomainRespList(tenantId, List.of(domain)).getFirst();
    }

    private List<BizDomainResp> toBizDomainRespList(Long tenantId, List<BizDomain> domains) {
        if (domains.isEmpty()) {
            return List.of();
        }
        Set<Long> domainIds = domains.stream().map(BizDomain::getId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<BizDomainResourceType> mappings = domainIds.isEmpty() ? List.of()
            : bizDomainResourceTypeMapper.selectByDomainIds(tenantId, domainIds);
        Set<Long> typeIds = mappings.stream().map(BizDomainResourceType::getResourceTypeId).collect(Collectors.toSet());
        Map<Long, String> typeCodeById = new HashMap<>();
        if (!typeIds.isEmpty()) {
            for (TypeDefinition td : typeDefinitionDomainService.selectValidByIds(tenantId, typeIds)) {
                if ("resource_type".equals(td.getTypeKey()) && td.getTypeCode() != null) {
                    typeCodeById.put(td.getId(), td.getTypeCode().toUpperCase(Locale.ROOT));
                }
            }
        }
        Map<Long, Set<String>> codesByDomainId = new HashMap<>();
        for (BizDomainResourceType mapping : mappings) {
            String code = typeCodeById.get(mapping.getResourceTypeId());
            if (code != null) {
                codesByDomainId.computeIfAbsent(mapping.getBizDomainId(), ignored -> new TreeSet<>()).add(code);
            }
        }
        return domains.stream().map(d -> new BizDomainResp(
            d.getId(),
            d.getTenantId(),
            d.getCode(),
            d.getName(),
            d.getDescription(),
            Boolean.TRUE.equals(d.getGlobal()),
            Boolean.TRUE.equals(d.getClassificationDeclared()),
            List.copyOf(codesByDomainId.getOrDefault(d.getId(), Set.of())),
            d.getCreatedAt()
        )).toList();
    }
}
