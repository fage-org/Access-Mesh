package cn.ac.fage.accessmesh.access.type.service.impl;

import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceApiMappingDomainService;
import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationImplicationReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationKeyReq;
import cn.ac.fage.accessmesh.access.type.dto.req.OperationUpdateReq;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationImplicationResp;
import cn.ac.fage.accessmesh.access.type.dto.resp.OperationPermissionResp;
import cn.ac.fage.accessmesh.access.type.entity.OperationImplication;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.enums.ResourceType;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.type.mapper.TypeDefinitionMapper;
import cn.ac.fage.accessmesh.access.type.service.OperationAppService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationImplicationDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChange;
import cn.ac.fage.accessmesh.access.infrastructure.PermissionChangeContext;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleResourcePermissionDomainService;
import cn.ac.fage.accessmesh.access.grant.service.domain.GrantOriginDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorContext;
import cn.ac.fage.accessmesh.access.infrastructure.util.OperatorUtil;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import cn.ac.fage.accessmesh.access.engine.constant.OperationCode;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 操作权限管理服务实现类
 * <p>
 * 提供操作权限（OperationPermission）的CRUD操作与操作蕴含边的增删查。
 * 操作身份为 (tenant, resource_type, code) 与主键 id；操作间覆盖关系由蕴含边表达
 * （T-ACCESS-172 去位掩码，操作不再占位）。所有操作均经QueryGate判定门禁；
 * 写路径与类型生命周期写路径共持 RESOURCE_ENTITY 树写锁并在锁内解析身份。
 * 批量删除操作采用批量软删除策略，避免N+1查询问题。
 * </p>
 */
@Service
public class OperationAppServiceImpl implements OperationAppService {

    private final DependencyCompilationDomainService compilation;
    private final ResourceApiMappingDomainService apiMappings;
    private final OperationPermissionMapper operationPermissionMapper;
    private final OperationImplicationDomainService implications;
    private final TypeResolutionService typeResolutionService;
    private final QueryGate queryGate;
    private final TypeDefinitionMapper typeDefinitionMapper;
    private final GrantOriginDomainService grantOriginDomainService;
    private final PermissionConflictDomainService conflictRules;
    private final TreeWriteLockSupport treeWriteLockSupport;
    private final RoleResourcePermissionDomainService roleResourcePermissionDomainService;
    private final AutoGrantMaterializationDomainService autoGrantMaterializationDomainService;

    /**
     * 构造函数注入依赖
     *
     * @param operationPermissionMapper                操作权限数据访问层
     * @param implications                             操作蕴含边领域服务（覆盖关系的唯一读写面）
     * @param typeResolutionService                    类型解析服务
     * @param queryGate                                权限查询判定门面
     * @param typeDefinitionMapper                     类型定义数据访问层（追加操作的授权根钩子目标类型装载，T-PERM-062）
     * @param grantOriginDomainService                 类型授权根域服务（自定义类型追加操作同事务补种，T-PERM-062）
     * @param conflictRules                            冲突规则域服务（操作删除的 PERM_MUTEX 引用守卫）
     * @param treeWriteLockSupport                     树写锁（resource_type 类型生命周期写路径共持 RESOURCE_ENTITY 锁）
     */
    public OperationAppServiceImpl(OperationPermissionMapper operationPermissionMapper,
                                      OperationImplicationDomainService implications,
                                      TypeResolutionService typeResolutionService,
                                      QueryGate queryGate,
                                      TypeDefinitionMapper typeDefinitionMapper,
                                      GrantOriginDomainService grantOriginDomainService,
                                      PermissionConflictDomainService conflictRules,
                                      TreeWriteLockSupport treeWriteLockSupport,
                                      DependencyCompilationDomainService compilation,
                                      RoleResourcePermissionDomainService roleResourcePermissionDomainService,
                                      AutoGrantMaterializationDomainService autoGrantMaterializationDomainService, ResourceApiMappingDomainService apiMappings) {
        this.compilation = compilation;
        this.apiMappings = apiMappings;
        this.operationPermissionMapper = operationPermissionMapper;
        this.implications = implications;
        this.typeResolutionService = typeResolutionService;
        this.queryGate = queryGate;
        this.typeDefinitionMapper = typeDefinitionMapper;
        this.grantOriginDomainService = grantOriginDomainService;
        this.conflictRules = conflictRules;
        this.treeWriteLockSupport = treeWriteLockSupport;
        this.roleResourcePermissionDomainService = roleResourcePermissionDomainService;
        this.autoGrantMaterializationDomainService = autoGrantMaterializationDomainService;
    }

    /**
     * 创建操作权限
     * <p>
     * 创建新的操作权限定义并绑定资源类型；新建操作默认无覆盖出边，覆盖关系经蕴含边接口显式配置。
     * 需要OPERATION:CREATE权限。
     * </p>
     *
     * @param tenantId         租户ID
     * @param resourceTypeCode 资源类型编码
     * @param code             操作码（如VIEW、EXPORT）
     * @param name             操作名称
     * @param operatorId       操作者ID，可选
     * @return 创建的操作权限响应
     * @throws SecurityException 无权限时抛出
     * @throws BizException      资源类型不存在时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public OperationPermissionResp createOperation(Long tenantId, String resourceTypeCode, String code, String name, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        // 权限校验
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.CREATE)) {
            throw new SecurityException("No permission to create operation");
        }

        // 类型首次解析在共同资源树锁内完成，避免锁前缓存或旧身份参与创建。
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        TypeDefinition typeDef = typeDefinitionMapper.selectByTypeKeyAndCode(tenantId, "resource_type", resourceTypeCode);
        if (typeDef == null) {
            throw new BizException(AccessErrorCode.TYPE_CODE_NOT_FOUND.getCode(),
                "Unknown resourceTypeCode: " + resourceTypeCode);
        }
        Integer resourceType = typeDef.getTypeValue();
        OperationPermission op = new OperationPermission();
        op.setTenantId(tenantId);
        op.setResourceType(resourceType);
        op.setCode(code);
        op.setName(name);
        op.setCreatedBy(operatorId);
        LocalDateTime now = LocalDateTime.now();
        op.setCreatedAt(now);
        op.setUpdatedAt(now);
        op.setDeleteFlag(0L);
        operationPermissionMapper.insert(op);
        PermissionChangeContext.markServiceCodes(tenantId,
            apiMappings.selectServiceCodesByRequiredOperationTypes(tenantId, Set.of(resourceType)));
        // T-PERM-062：自定义 resource_type 追加操作同事务向类型所有者补种该操作的首授行——
        // 不钩则新操作无人能首授；is_system 类型不钩（内置类型转授链收窄是既有产品选择，
        // T-PERM-027 口径维持）。所有者以 type_definition.grant_origin_role_id 为准
        //（缺失缺省引导角色；解析失败整单回滚）
        if (!Boolean.TRUE.equals(typeDef.getIsSystem())) {
            Long ownerRoleId = grantOriginDomainService.resolveOwnerRoleId(tenantId, typeDef);
            grantOriginDomainService.seedAuthorityRootGrants(
                tenantId, ownerRoleId, resourceType, List.of(op.getId()), operatorId);
            PermissionChangeContext.markRoles(tenantId, ownerRoleId);
        }
        return toResp(op, impliedIdsByOperation(tenantId, Set.of(resourceType)));
    }

    /**
     * 获取操作权限详情
     * <p>
     * 以业务键 (resourceTypeCode, code) 查询操作权限完整信息（T-PERM-028；
     * 全局操作概念已退役，resourceTypeCode 必填）。类型级 OPERATION:VIEW 门禁。
     * </p>
     *
     * @param tenantId 租户ID
     * @param key      操作权限业务键
     * @return 操作权限响应
     * @throws SecurityException 无 VIEW 权限时抛出
     * @throws BizException      业务键查不到（20005）或资源类型不存在（20021）时抛出
     */
    @Override
    @Transactional(readOnly = true)
    public OperationPermissionResp getOperation(Long tenantId, OperationKeyReq key) {
        // T-PERM-028：详情读门禁（类型级 OPERATION:VIEW，对齐 list 门禁先例）
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on OPERATION");
        }
        OperationPermission op = selectOperationByBusinessKey(tenantId, key);
        return toResp(op, impliedIdsByOperation(tenantId, Set.of(op.getResourceType())));
    }

    /**
     * 以业务键定位有效操作权限（全局操作已退役：resourceTypeCode 必填）
     *
     * @param tenantId 租户ID
     * @param key      操作权限业务键
     * @return 操作权限实体
     * @throws BizException 资源类型不存在（20021）或操作不存在（20005）时抛出
     */
    private OperationPermission selectOperationByBusinessKey(Long tenantId, OperationKeyReq key) {
        Integer resourceType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", key.resourceTypeCode());
        return requireOperation(tenantId, key, resourceType);
    }

    private OperationPermission requireOperation(Long tenantId, OperationKeyReq key, Integer resourceType) {
        if (resourceType == null) {
            throw new BizException(AccessErrorCode.TYPE_CODE_NOT_FOUND.getCode(), "Unknown resourceTypeCode: " + key.resourceTypeCode());
        }
        OperationPermission op = operationPermissionMapper.selectByResourceTypeAndCode(tenantId, resourceType, key.code());
        if (op == null) {
            throw new BizException(AccessErrorCode.OPERATION_NOT_FOUND.getCode(),
                "Operation not found: " + key.resourceTypeCode() + ":" + key.code());
        }
        return op;
    }

    /**
     * 查询操作权限列表
     * <p>
     * 根据资源类型过滤查询操作权限列表，用于获取某资源类型支持的所有操作及其直接覆盖关系。
     * </p>
     *
     * @param tenantId         租户ID
     * @param resourceTypeCode 资源类型编码，可选过滤条件
     * @return 操作权限响应列表
     */
    @Override
    @Transactional(readOnly = true)
    public List<OperationPermissionResp> listOperations(Long tenantId, String resourceTypeCode) {
        // T-PERM-042：授权页操作列表读门禁（architecture §14.5 终态，类型级 OPERATION:VIEW）
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on OPERATION");
        }
        Integer resourceType = null;
        if (resourceTypeCode != null && !resourceTypeCode.isBlank()) {
            resourceType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", resourceTypeCode);
            // 未知类型 fail-closed：返回空列表而非回退全量（与 role-resource-permission/list 同口径）
            if (resourceType == null) {
                return List.of();
            }
        }
        // 操作定义仅按类型返回（全局操作概念已退役，2026-08-30 设计定案）
        List<OperationPermission> operations = operationPermissionMapper
            .selectByTenantAndResourceType(tenantId, resourceType);
        if (operations.isEmpty()) {
            return List.of();
        }
        // 类型反解走批量（逐项 resolveTypeCode 为循环内类型解析禁止模式——冷缓存 N+1）；
        // 批量查询只返回未软删类型——类型定义已删除的操作行（孤儿行）fail-closed 过滤，
        // 不回退逐项解析（回退会在冷缓存逐行单查且返回 null 违反契约「恒非空」）
        Set<Integer> typeValues = operations.stream()
            .map(OperationPermission::getResourceType)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Integer, String> typeCodes = typeValues.isEmpty() ? Map.of()
            : typeResolutionService.batchResolveTypeCodes(tenantId, "resource_type", typeValues);
        Map<Long, List<Long>> impliedIds = impliedIdsByOperation(tenantId, typeValues);
        return operations.stream()
            .filter(op -> typeCodes.containsKey(op.getResourceType()))
            .map(op -> toResp(op, typeCodes, impliedIds))
            .collect(Collectors.toList());
    }

    /**
     * 更新操作权限
     * <p>
     * 以业务键 (resourceTypeCode, code) 定位后更新名称（操作不再占位，覆盖关系经蕴含边接口维护）。
     * 需要OPERATION:MANAGE权限（T-PERM-028：业务键定位，编码/类型不可更新）。
     * </p>
     *
     * @param tenantId   租户ID
     * @param req        操作更新请求（业务键 + 可编辑字段）
     * @param operatorId 操作者ID，可选
     * @return 更新后的操作权限响应
     * @throws SecurityException 无权限时抛出
     * @throws BizException      业务键查不到或资源类型不存在时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public OperationPermissionResp updateOperation(Long tenantId, OperationUpdateReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        // 权限校验
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to update operation");
        }

        // 与类型生命周期写路径共持 RESOURCE_ENTITY 树写锁并锁内重读（T-PERM-062）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        TypeDefinition currentType = typeDefinitionMapper.selectByTypeKeyAndCode(
            tenantId, "resource_type", req.resourceTypeCode());
        OperationPermission op = requireOperation(tenantId, new OperationKeyReq(req.resourceTypeCode(), req.code()),
            currentType == null ? null : currentType.getTypeValue());
        if (req.name() != null) op.setName(req.name());
        op.setUpdatedAt(LocalDateTime.now());
        op.setUpdatedBy(operatorId);
        operationPermissionMapper.update(op);
        return toResp(op, impliedIdsByOperation(tenantId, Set.of(op.getResourceType())));
    }

    /**
     * 批量删除操作权限
     * <p>
     * 以业务键批量定位后批量软删除（T-PERM-028）。按 resourceTypeCode 分组批量解析，
     * 避免N+1问题。需要OPERATION:MANAGE权限。任一操作仍被授权行、接口映射、蕴含边、
     * PERM_MUTEX 规则、依赖声明或编译图引用时整批拒绝（零副作用）。
     * </p>
     *
     * @param tenantId   租户ID
     * @param keys       操作权限业务键列表
     * @param operatorId 操作者ID，可选
     * @throws SecurityException 无权限时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void deleteOperations(Long tenantId, List<OperationKeyReq> keys, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);

        // 权限校验
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to delete operations");
        }

        if (keys == null || keys.isEmpty()) {
            return;
        }

        // 与类型生命周期写路径共持 RESOURCE_ENTITY 树写锁，锁内直查数据库解析类型与操作（不走 TYPE_VALUE 缓存）
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);

        // 业务键解析为实体：按 resourceTypeCode 一次直查 type_definition + 一次跨类型查操作（避免 N+1 与陈旧缓存）
        ResolvedDeleteBatch resolved = resolveOperationsByKeysFromDb(tenantId, keys);
        List<OperationPermission> entities = resolved.operations();

        if (entities.isEmpty()) {
            return;
        }

        // 收集有效ID
        Set<Long> validIds = entities.stream()
            .map(OperationPermission::getId)
            .collect(Collectors.toSet());
        Set<Integer> typeValues = entities.stream()
            .map(OperationPermission::getResourceType)
            .filter(Objects::nonNull)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        // 操作删除全引用守卫（重构方案 §2.1）：全部引用面在首个写入之前校验。
        // 授权行守卫不计 AUTHORITY_ROOT 基座（走下方种子级联清理）；死角色持有的行不构成引用
        Set<Long> referencedByGrants = roleResourcePermissionDomainService.selectReferencedOperationIds(tenantId, validIds);
        if (!referencedByGrants.isEmpty()) {
            throw new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(),
                AccessErrorCode.OPERATION_REFERENCED.getMessage() + " (referenced by grants, operationIds="
                    + referencedByGrants.stream().sorted().toList() + ")");
        }
        apiMappings.assertOperationsUnreferenced(tenantId, validIds);
        List<OperationImplication> referencingEdges = implications.selectByOperationIds(tenantId, validIds);
        if (!referencingEdges.isEmpty()) {
            throw new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(),
                AccessErrorCode.OPERATION_REFERENCED.getMessage()
                    + " (referenced by operation implications=" + referencingEdges.stream().map(OperationImplication::getId).sorted().toList() + ")");
        }
        conflictRules.assertOperationsUnreferenced(tenantId, validIds);
        compilation.assertOperationsUnreferenced(tenantId, validIds);

        PermissionChangeContext.markServiceCodes(tenantId,
            apiMappings.selectServiceCodesByRequiredOperationTypes(tenantId, typeValues));
        // 批量软删除（单条SQL）
        LocalDateTime now = LocalDateTime.now();
        operationPermissionMapper.softDeleteBatch(tenantId, new ArrayList<>(validIds), now);
        // T-PERM-062：被删自定义类型操作的种子行同事务级联清理——不清则残留行指向已删操作定义
        // 成 inert 死行且 20061 不可改删（对齐 T-PERM-050 类型删除级联）；直接复用锁内查出的类型行
        Map<Integer, TypeDefinition> typeDefsByValue = resolved.typeDefsByValue();
        Map<Integer, Set<Long>> seedIdsByTypeValue = new LinkedHashMap<>();
        for (OperationPermission op : entities) {
            if (op.getResourceType() != null) seedIdsByTypeValue
                .computeIfAbsent(op.getResourceType(), k -> new LinkedHashSet<>()).add(op.getId());
        }
        Map<Integer, Set<Long>> customSeedIds = new LinkedHashMap<>();
        seedIdsByTypeValue.forEach((typeValue, ids) -> {
            TypeDefinition typeDef = typeDefsByValue.get(typeValue);
            if (typeDef != null && !Boolean.TRUE.equals(typeDef.getIsSystem())) customSeedIds.put(typeValue, ids);
        });
        if (!customSeedIds.isEmpty()) {
            Set<Long> affected = grantOriginDomainService.removeOperationAuthorityRootGrants(tenantId, customSeedIds);
            PermissionChangeContext.markRoles(tenantId, affected);
        }
        // 操作删除触发面：系统类型与自定义类型同样重编译该类型的依赖声明，并同事务重算受影响角色 AUTO_DEP
        Set<String> changedTypeCodes = typeValues.stream()
            .map(typeDefsByValue::get)
            .filter(Objects::nonNull)
            .map(TypeDefinition::getTypeCode)
            .collect(Collectors.toSet());
        if (!changedTypeCodes.isEmpty()) {
            Set<Long> affectedEntities = compilation.typesChanged(tenantId, changedTypeCodes, false, now);
            Set<Long> changedRoles = autoGrantMaterializationDomainService.recomputeByResourceEntities(tenantId, affectedEntities);
            PermissionChangeContext.markRoles(tenantId, changedRoles);
        }
    }

    private record ResolvedDeleteBatch(List<OperationPermission> operations,
                                       Map<Integer, TypeDefinition> typeDefsByValue) {}

    /**
     * 锁内批量解析业务键为有效操作权限实体（直查数据库，不经 TYPE_VALUE/TYPE_CODE 缓存）。
     * <p>
     * 一次 selectByTypeKeyAndCodes（带 flushCache）直查全部类型行 + 一次跨类型
     * selectByTenantResourceTypesAndOpCodes 查询，再按 (resourceType, code) 二元组内存
     * 精确过滤——查询次数不随请求内资源类型数增长，且避免锁内吃到类型删后重建的陈旧缓存。
     * </p>
     *
     * @param tenantId 租户ID
     * @param keys     操作权限业务键列表
     * @return 命中的有效操作实体与对应类型定义（未命中的键静默跳过，对齐原 ids 批删语义）
     */
    private ResolvedDeleteBatch resolveOperationsByKeysFromDb(Long tenantId, List<OperationKeyReq> keys) {
        // 保留 typeCode → codes 分组（二元组必须按原始请求构造，拍平成两个集合再做笛卡尔
        // 会误命中 ROLE:DELETE / USER:VIEW 等未请求组合——复评 P1 回归修复）
        Map<String, Set<String>> typedByTypeCode = new LinkedHashMap<>();
        for (OperationKeyReq key : keys) {
            if (key == null || key.code() == null || key.code().isBlank()
                || key.resourceTypeCode() == null || key.resourceTypeCode().isBlank()) {
                continue;
            }
            typedByTypeCode.computeIfAbsent(key.resourceTypeCode(), k -> new LinkedHashSet<>()).add(key.code());
        }
        if (typedByTypeCode.isEmpty()) {
            return new ResolvedDeleteBatch(List.of(), Map.of());
        }

        List<TypeDefinition> typeDefs = typeDefinitionMapper.selectByTypeKeyAndCodes(
            tenantId, "resource_type", typedByTypeCode.keySet());
        if (typeDefs.isEmpty()) {
            return new ResolvedDeleteBatch(List.of(), Map.of());
        }
        Map<String, TypeDefinition> typeDefsByCode = new LinkedHashMap<>();
        Map<Integer, TypeDefinition> typeDefsByValue = new LinkedHashMap<>();
        for (TypeDefinition td : typeDefs) {
            if (td.getTypeCode() != null && td.getTypeValue() != null) {
                typeDefsByCode.putIfAbsent(td.getTypeCode(), td);
                typeDefsByValue.putIfAbsent(td.getTypeValue(), td);
            }
        }
        Set<Integer> resolvedTypes = typeDefsByValue.keySet();
        if (resolvedTypes.isEmpty()) {
            return new ResolvedDeleteBatch(List.of(), Map.of());
        }
        // 请求二元组集合（typeValue:code）：仅由「已解析类型 × 该类型实际请求的码」构造，
        // 未知类型码的键静默跳过；跨类型 SQL 的笛卡尔超集行由此精确过滤
        Set<String> pairs = new LinkedHashSet<>();
        for (Map.Entry<String, Set<String>> entry : typedByTypeCode.entrySet()) {
            TypeDefinition typeDef = typeDefsByCode.get(entry.getKey());
            if (typeDef == null) {
                continue;
            }
            for (String code : entry.getValue()) {
                pairs.add(BusinessKeyUtil.operationCodeKey(typeDef.getTypeValue(), code));
            }
        }
        Set<String> allTypedCodes = typedByTypeCode.values().stream()
            .flatMap(Set::stream).collect(Collectors.toSet());
        List<OperationPermission> entities = new ArrayList<>();
        for (OperationPermission op : operationPermissionMapper.selectByTenantResourceTypesAndOpCodes(tenantId, resolvedTypes, allTypedCodes)) {
            if (pairs.contains(BusinessKeyUtil.operationCodeKey(op.getResourceType(), op.getCode()))) {
                entities.add(op);
            }
        }
        return new ResolvedDeleteBatch(entities, typeDefsByValue);
    }

    /**
     * 新增操作蕴含边：与操作定义写路径共持 RESOURCE_ENTITY 树写锁，锁内解析两端后交领域服务校验落库
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public OperationImplicationResp addImplication(Long tenantId, OperationImplicationReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to manage operation implications");
        }
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        Integer resourceType = requireTypeValue(tenantId, req.resourceTypeCode());
        OperationPermission parent = requireOperation(tenantId,
            new OperationKeyReq(req.resourceTypeCode(), req.parentOperationCode()), resourceType);
        OperationPermission implied = requireOperation(tenantId,
            new OperationKeyReq(req.resourceTypeCode(), req.impliedOperationCode()), resourceType);
        OperationImplication edge = implications.addImplication(tenantId, parent, implied, operatorId);
        recomputeDerivedGrants(tenantId, resourceType);
        return new OperationImplicationResp(edge.getId(), req.resourceTypeCode(),
            parent.getId(), parent.getCode(), implied.getId(), implied.getCode(), edge.getCreatedAt());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    @PermissionChange
    public void removeImplication(Long tenantId, OperationImplicationReq req, Long operatorId) {
        operatorId = OperatorUtil.resolveOrDefault(operatorId);
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.MANAGE)) {
            throw new SecurityException("No permission to manage operation implications");
        }
        treeWriteLockSupport.lockTreeWrites(tenantId, TreeWriteLockSupport.TreeLockTarget.RESOURCE_ENTITY);
        Integer resourceType = requireTypeValue(tenantId, req.resourceTypeCode());
        OperationPermission parent = requireOperation(tenantId,
            new OperationKeyReq(req.resourceTypeCode(), req.parentOperationCode()), resourceType);
        OperationPermission implied = requireOperation(tenantId,
            new OperationKeyReq(req.resourceTypeCode(), req.impliedOperationCode()), resourceType);
        // 边本就不存在（幂等重放）时覆盖关系未变：不重算、不登记失效
        if (implications.removeImplication(tenantId, resourceType, parent.getId(), implied.getId())) {
            recomputeDerivedGrants(tenantId, resourceType);
        }
    }

    /**
     * 覆盖关系变更触发面（T-ACCESS-172）：蕴含边增删不改变依赖声明编译结果与编译边集合，
     * 只影响触发覆盖判定，因此仅按该类型定位编译图源端点并同事务重算受影响角色 AUTO_DEP，
     * 不重编译声明、不重建编译边、不置 service_manifest_sync.is_dirty；同时登记相关服务编码与
     * 可见范围失效（确保无映射与无依赖场景下 ORG_VISIBILITY 同样刷新）。
     */
    private void recomputeDerivedGrants(Long tenantId, Integer resourceType) {
        PermissionChangeContext.markVisibility(tenantId);
        PermissionChangeContext.markServiceCodes(tenantId,
            apiMappings.selectServiceCodesByRequiredOperationTypes(tenantId, Set.of(resourceType)));
        Set<Long> affectedEntities = compilation.selectAffectedEntitiesForImplicationChange(tenantId, resourceType);
        Set<Long> changedRoles = autoGrantMaterializationDomainService.recomputeByResourceEntities(tenantId, affectedEntities);
        PermissionChangeContext.markRoles(tenantId, changedRoles);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OperationImplicationResp> listImplications(Long tenantId, String resourceTypeCode) {
        Long operatorId = OperatorContext.getOperatorId();
        if (!queryGate.hasPermissionByCode(tenantId, operatorId, ResourceTypeCode.OPERATION, null, OperationCode.VIEW)) {
            throw new SecurityException("Permission denied: VIEW on OPERATION");
        }
        List<OperationImplication> edges;
        if (resourceTypeCode != null && !resourceTypeCode.isBlank()) {
            Integer resourceType = typeResolutionService.resolveTypeValue(tenantId, "resource_type", resourceTypeCode);
            if (resourceType == null) {
                return List.of();
            }
            edges = implications.selectByResourceTypes(tenantId, Set.of(resourceType));
        } else {
            // 不带类型过滤：直接取全租户的边，类型码由边回填
            edges = implications.selectByTenantId(tenantId);
        }
        if (edges.isEmpty()) {
            return List.of();
        }
        Set<Long> operationIds = edges.stream()
            .flatMap(edge -> java.util.stream.Stream.of(edge.getParentOpId(), edge.getImpliedOpId()))
            .collect(Collectors.toSet());
        Map<Long, OperationPermission> operations = operationPermissionMapper.selectValidByIds(tenantId, operationIds).stream()
            .collect(Collectors.toMap(OperationPermission::getId, op -> op, (a, b) -> a));
        Map<Integer, String> typeCodes = typeResolutionService.batchResolveTypeCodes(tenantId, "resource_type",
            edges.stream().map(OperationImplication::getResourceType).filter(Objects::nonNull).collect(Collectors.toSet()));
        List<OperationImplicationResp> result = new ArrayList<>();
        for (OperationImplication edge : edges) {
            OperationPermission parent = operations.get(edge.getParentOpId());
            OperationPermission implied = operations.get(edge.getImpliedOpId());
            String typeCode = typeCodes.get(edge.getResourceType());
            if (parent == null || implied == null || typeCode == null) {
                continue;
            }
            result.add(new OperationImplicationResp(edge.getId(), typeCode,
                parent.getId(), parent.getCode(), implied.getId(), implied.getCode(), edge.getCreatedAt()));
        }
        return result;
    }

    /** 锁内读取资源类型行并取其类型值；类型不存在返回 null（由后续 requireOperation 统一报 20021）。 */
    private Integer requireTypeValue(Long tenantId, String resourceTypeCode) {
        TypeDefinition type = typeDefinitionMapper.selectByTypeKeyAndCode(tenantId, "resource_type", resourceTypeCode);
        return type == null ? null : type.getTypeValue();
    }

    /** 覆盖方操作 ID → 其直接覆盖的操作 ID 列表（按蕴含边 id 升序，保持展示稳定）。 */
    private Map<Long, List<Long>> impliedIdsByOperation(Long tenantId, Set<Integer> resourceTypes) {
        Map<Long, List<Long>> result = new LinkedHashMap<>();
        for (OperationImplication edge : implications.selectByResourceTypes(tenantId, resourceTypes)) {
            result.computeIfAbsent(edge.getParentOpId(), ignored -> new ArrayList<>()).add(edge.getImpliedOpId());
        }
        return result;
    }

    /**
     * 将OperationPermission实体转换为响应对象
     * <p>
     * 转换时解析资源类型编码和名称。
     * </p>
     *
     * @param op        操作权限实体
     * @param impliedIds 覆盖方操作 ID → 直接覆盖的操作 ID 列表
     * @return 操作权限响应对象
     */
    private OperationPermissionResp toResp(OperationPermission op, Map<Long, List<Long>> impliedIds) {
        String resourceTypeName = ResourceType.safeGetLabel(op.getResourceType());

        return new OperationPermissionResp(
            op.getId(), op.getTenantId(),
            typeResolutionService.resolveTypeCode(op.getTenantId(), "resource_type", op.getResourceType()),
            resourceTypeName,
            op.getCode(), op.getName(), impliedIds.getOrDefault(op.getId(), List.of()),
            op.getCreatedAt(), op.getUpdatedAt()
        );
    }

    /** 列表路径专用：类型码只消费批量反解结果，不做逐项回退（孤儿行由调用方 fail-closed 过滤） */
    private OperationPermissionResp toResp(OperationPermission op, Map<Integer, String> typeCodeByValue,
                                           Map<Long, List<Long>> impliedIds) {
        String resourceTypeName = ResourceType.safeGetLabel(op.getResourceType());

        return new OperationPermissionResp(
            op.getId(), op.getTenantId(),
            typeCodeByValue.get(op.getResourceType()),
            resourceTypeName,
            op.getCode(), op.getName(), impliedIds.getOrDefault(op.getId(), List.of()),
            op.getCreatedAt(), op.getUpdatedAt()
        );
    }
}
