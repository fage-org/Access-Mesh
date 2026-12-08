package cn.ac.fage.accessmesh.access.resource.service.domain;

import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.resource.entity.PermissionDependencyDeclaration;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceDependency;
import cn.ac.fage.accessmesh.access.resource.mapper.PermissionDependencyDeclarationMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceDependencyMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceManifestSyncMapper;
import cn.ac.fage.accessmesh.access.sync.SyncKeyCodecUtil;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.ResourceTypeOwnershipGuard;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.exception.SystemException;
import cn.ac.fage.accessmesh.perm.common.dto.req.PermissionManifestReq.ResourceKey;
import cn.ac.fage.accessmesh.perm.common.util.BusinessKeyUtil;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;


/** 声明编译与图替换的复用领域逻辑；调用方持有资源树锁并负责事务。 */
@Service
public class DependencyCompilationDomainService {
    private final PermissionManifestNormalizer normalizer;
    private final DependencyCompiler compiler;
    private final PermissionDependencyDeclarationMapper declarationMapper;
    private final ServiceManifestSyncMapper stateMapper;
    private final ResourceDependencyMapper edgeMapper;
    private final ResourceEntityMapper resourceMapper;
    private final TypeDefinitionDomainService types;
    private final OperationPermissionDomainService operations;
    private final ResourceTypeOwnershipGuard ownership;

    public DependencyCompilationDomainService(PermissionManifestNormalizer normalizer, DependencyCompiler compiler,
            PermissionDependencyDeclarationMapper declarationMapper, ServiceManifestSyncMapper stateMapper,
            ResourceDependencyMapper edgeMapper, ResourceEntityMapper resourceMapper,
            TypeDefinitionDomainService types, OperationPermissionDomainService operations, ResourceTypeOwnershipGuard ownership) {
        this.normalizer = normalizer;
        this.compiler = compiler;
        this.declarationMapper = declarationMapper;
        this.stateMapper = stateMapper;
        this.edgeMapper = edgeMapper;
        this.resourceMapper = resourceMapper;
        this.types = types;
        this.operations = operations;
        this.ownership = ownership;
    }
    private record Input(Map<ResourceKey, Long> resources, Map<String, DependencyCompiler.TypeInfo> types,
                         List<OperationPermission> operations, List<ResourceDependency> existingEdges) {}

    public DependencyCompiler.Result compile(Long tenantId, String service, List<DependencyCompiler.Declaration> declarations,
                                              Map<String, PermissionDependencyDeclaration> old) {
        return compileInMemory(service, declarations, old, loadInputs(tenantId, declarations));
    }
    private Input loadInputs(Long tenantId, List<DependencyCompiler.Declaration> declarations) {
        Map<String, DependencyCompiler.TypeInfo> typeInfo = new HashMap<>();
        Map<Integer, String> codes = new HashMap<>();
        for (var type : types.selectByTenantAndTypeKey(tenantId, "resource_type")) {
            var owner = ownership.ownershipOf(type);
            typeInfo.put(type.getTypeCode(), new DependencyCompiler.TypeInfo(type.getTypeValue(),
                    ResourceTypeOwnershipGuard.MODE_SYNC.equals(owner.managedMode()) ? owner.syncSourceService() : null));
            codes.put(type.getTypeValue(), type.getTypeCode());
        }
        Set<ResourceKey> requested = new HashSet<>();
        declarations.forEach(d -> { requested.add(d.source()); requested.add(d.target()); });
        Set<Integer> values = requested.stream().map(k -> typeInfo.get(k.resourceTypeCode()))
                .filter(Objects::nonNull).map(DependencyCompiler.TypeInfo::value).collect(Collectors.toSet());
        Map<ResourceKey, Long> resources = new HashMap<>();
        List<ResourceKey> requestedList = new ArrayList<>(requested);
        SqlBatches.forEach(requestedList, batch -> {
            Set<Integer> batchTypes = batch.stream().map(k -> typeInfo.get(k.resourceTypeCode()))
                    .filter(Objects::nonNull).map(DependencyCompiler.TypeInfo::value).collect(Collectors.toSet());
            if (batchTypes.isEmpty()) return;
            var resourceRows = resourceMapper.selectByTypesAndCodesAndCodeTypes(tenantId, batchTypes,
                    batch.stream().map(ResourceKey::resourceCode).collect(Collectors.toSet()),
                    batch.stream().map(ResourceKey::codeType).collect(Collectors.toSet()));
            for (var row : resourceRows) {
                ResourceKey key = new ResourceKey(codes.get(row.getResourceType()), row.getCode(), row.getCodeType());
                if (requested.contains(key)) resources.put(key, row.getId());
            }
        });
        List<Integer> typeValues = new ArrayList<>(values);
        List<OperationPermission> operationRows = new ArrayList<>();
        SqlBatches.forEach(typeValues,
                batch -> operationRows.addAll(operations.selectByTenantAndResourceTypes(tenantId, new HashSet<>(batch))));
        return new Input(resources, typeInfo, operationRows, edgeMapper.selectByTenantId(tenantId));
    }
    private DependencyCompiler.Result compileInMemory(String service, List<DependencyCompiler.Declaration> declarations,
                                                        Map<String, PermissionDependencyDeclaration> old, Input input) {
        List<DependencyCompiler.Edge> retained = input.existingEdges().stream()
                .filter(e -> !service.equals(e.getOwnerServiceCode()))
                .map(e -> new DependencyCompiler.Edge(e.getResourceEntityId(), e.getDependsOnResourceEntityId(),
                        e.getSourceOperationId(), e.getRequiredOperationId())).toList();
        Set<String> stable = declarations.stream().filter(d -> {
            var row = old.get(d.businessKey());
            return row != null && PermissionDependencyDeclaration.COMPILE_STATUS_RESOLVED.equals(row.getCompileStatus())
                    && semanticHash(d).equals(row.getSemanticHash());
        }).map(DependencyCompiler.Declaration::businessKey).collect(Collectors.toSet());
        return compiler.compile(service, declarations, input.resources(), input.types(),
                input.operations(), retained, stable);
    }

    /** 边↔诊断声明对账键：服务 + 源/目标资源 + 触发操作 + 目标操作（与编译边唯一索引同维度）。 */
    private record EdgeKey(String service, Long source, Long target, Long trigger, Long required) {}
    public void replaceGraphs(Long tenantId, Map<String, List<DependencyCompiler.Edge>> graphs, LocalDateTime now) {
        Map<EdgeKey, Long> diagnosticIds = new HashMap<>();
        for (var row : loadScopes(tenantId, graphs.keySet())) {
            if (PermissionDependencyDeclaration.COMPILE_STATUS_RESOLVED.equals(row.getCompileStatus())) {
                for (Long required : DependencyOperationIds.parse(row.getRequiredOperationIds())) {
                    diagnosticIds.putIfAbsent(new EdgeKey(row.getSourceService(), row.getSourceResourceId(),
                            row.getTargetResourceId(), row.getSourceOperationId(), required), row.getId());
                }
            }
        }
        List<String> services = new ArrayList<>(graphs.keySet());
        SqlBatches.forEach(services, batch -> edgeMapper.removeCompiledScopes(tenantId, batch, now));
        List<ResourceDependency> compiled = new ArrayList<>();
        for (var entry : graphs.entrySet()) {
            String service = entry.getKey();
            for (var edge : entry.getValue()) {
                var row = new ResourceDependency();
                row.setTenantId(tenantId);
                row.setResourceEntityId(edge.sourceId());
                row.setDependsOnResourceEntityId(edge.targetId());
                row.setSourceOperationId(edge.sourceOperationId());
                row.setRequiredOperationId(edge.requiredOperationId());
                row.setDeclarationId(diagnosticIds.get(new EdgeKey(service, edge.sourceId(), edge.targetId(),
                        edge.sourceOperationId(), edge.requiredOperationId())));
                row.setOwnerServiceCode(service);
                row.setMaintainSource(ResourceDependency.MAINTAIN_SOURCE_MANIFEST);
                row.setCreatedAt(now);
                row.setUpdatedAt(now);
                row.setDeleteFlag(0L);
                compiled.add(row);
            }
        }

        SqlBatches.forEach(compiled, batch -> {
            if (edgeMapper.insertBatch(batch) != batch.size()) throw failure("compiled edge write count mismatch");
        });
    }

    /**
     * 装载租户全部有效编译边（物化共享图装载，T-PERM-072）。
     * <p>
     * 不按资源启停过滤；grant 能力包经本方法读取编译图（跨包不互读 mapper）。
     * 写路径调用方（物化/编译入口）持有资源树锁；只读解释/预览（T-PERM-073）经
     * REPEATABLE_READ 一致视图消费，不取写锁（设计 §11/§12 定案形态）。
     * 本方法无缓存直读、不声明独立事务（与类级硬契约一致）。
     * </p>
     */
    public List<DependencyCompiler.Edge> loadCompiledEdges(Long tenantId) {
        return edgeMapper.selectByTenantId(tenantId).stream()
                .map(e -> new DependencyCompiler.Edge(e.getResourceEntityId(), e.getDependsOnResourceEntityId(),
                        e.getSourceOperationId(), e.getRequiredOperationId())).toList();
    }

    /**
     * 装载租户全部有效声明行（T-PERM-073）：解释的边声明引用、声明诊断与对账共用。
     * <p>
     * 与 {@link #loadCompiledEdges} 同口径：无缓存直读、不声明独立事务，grant 能力包经
     * 本方法读取（跨包不互读 mapper）。REJECTED 行含 rejectReason 供诊断；RESOLVED 行
     * 携带编译键（source/target/触发操作 ID 与目标操作 ID 集合）供边↔声明对账。
     * </p>
     */
    public List<PermissionDependencyDeclaration> loadDeclarations(Long tenantId) {
        return declarationMapper.selectByTenantId(tenantId);
    }

    /**
     * 操作删除引用守卫（T-ACCESS-172）：任一候选操作被有效依赖声明或编译边引用时整批拒绝。
     * 编译边与 RESOLVED 声明按操作 ID 匹配；降级为 REJECTED 的声明没有解析后的操作 ID
     * （触发操作列为 NULL、目标操作集合为空数组），按声明原文的操作码匹配候选操作的业务键
     * （类型码:操作码），与类型删除按声明原文回收同口径。声明行量小，在内存比对；
     * 调用方持有资源树锁。
     */
    public void assertOperationsUnreferenced(Long tenantId, Set<Long> operationIds) {
        if (operationIds == null || operationIds.isEmpty()) return;
        List<PermissionDependencyDeclaration> declarations = declarationMapper.selectByTenantId(tenantId);
        // 业务键要读类型定义与操作行：只在存在未解析声明时才取
        Set<String> operationKeys = declarations.stream().anyMatch(DependencyCompilationDomainService::unresolved)
                ? operationKeys(tenantId, operationIds) : Set.of();
        List<Long> referencingDeclarations = declarations.stream()
                .filter(row -> references(row.getSourceOperationId(), operationIds)
                        || DependencyOperationIds.parse(row.getRequiredOperationIds()).stream().anyMatch(operationIds::contains)
                        || (unresolved(row) && !operationKeys.isEmpty() && namesAnyOperation(row, operationKeys)))
                .map(PermissionDependencyDeclaration::getId).sorted().toList();
        List<Long> referencingEdges = edgeMapper.selectByTenantId(tenantId).stream()
                .filter(edge -> references(edge.getSourceOperationId(), operationIds)
                        || references(edge.getRequiredOperationId(), operationIds))
                .map(ResourceDependency::getId).sorted().toList();
        if (!referencingDeclarations.isEmpty() || !referencingEdges.isEmpty()) {
            throw new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(),
                    AccessErrorCode.OPERATION_REFERENCED.getMessage() + " (dependency declarations="
                            + referencingDeclarations + ", compiled edges=" + referencingEdges + ")");
        }
    }

    /** 未解析出操作 ID 的声明行（降级为 REJECTED）：操作引用只能按声明原文判定。 */
    private static boolean unresolved(PermissionDependencyDeclaration row) {
        return !PermissionDependencyDeclaration.COMPILE_STATUS_RESOLVED.equals(row.getCompileStatus());
    }

    /** 声明原文是否点名候选操作：源资源的触发操作码或目标资源的要求操作码（各按自己的资源类型码）。 */
    private boolean namesAnyOperation(PermissionDependencyDeclaration row, Set<String> operationKeys) {
        DependencyCompiler.Declaration declaration = normalizer.readDeclaration(row.getDeclarationPayload());
        boolean trigger = declaration.source() != null && declaration.sourceOperationCode() != null
                && operationKeys.contains(BusinessKeyUtil.operationCodeKey(
                    declaration.source().resourceTypeCode(), declaration.sourceOperationCode()));
        return trigger || (declaration.target() != null && declaration.requiredOperationCodes().stream().anyMatch(code ->
                operationKeys.contains(BusinessKeyUtil.operationCodeKey(declaration.target().resourceTypeCode(), code))));
    }

    /** 候选操作的业务键集合（类型码:操作码）；类型定义已不存在时该操作无法被声明原文按类型码命中。 */
    private Set<String> operationKeys(Long tenantId, Set<Long> operationIds) {
        Map<Integer, String> typeCodeByValue = new HashMap<>();
        for (var type : types.selectByTenantAndTypeKey(tenantId, "resource_type")) {
            typeCodeByValue.put(type.getTypeValue(), type.getTypeCode());
        }
        Set<String> keys = new HashSet<>();
        for (OperationPermission operation : operations.selectValidByIds(tenantId, operationIds)) {
            String typeCode = typeCodeByValue.get(operation.getResourceType());
            if (typeCode != null && operation.getCode() != null) {
                keys.add(BusinessKeyUtil.operationCodeKey(typeCode, operation.getCode()));
            }
        }
        return keys;
    }

    private static boolean references(Long operationId, Set<Long> operationIds) {
        return operationId != null && operationIds.contains(operationId);
    }

    /**
     * 只读判环：在租户现有编译图上追加 source→target 是否成环，与编译判环同一实现
     * （{@link IncrementalTopologicalOrder} 迭代式增量拓扑序）。不取写锁，读到的是调用时刻的图。
     */
    public boolean wouldFormCycle(Long tenantId, Long sourceId, Long targetId) {
        Map<Long, Set<Long>> adjacency = new HashMap<>();
        for (ResourceDependency edge : edgeMapper.selectByTenantId(tenantId)) {
            adjacency.computeIfAbsent(edge.getResourceEntityId(), ignored -> new HashSet<>())
                    .add(edge.getDependsOnResourceEntityId());
        }
        return IncrementalTopologicalOrder.of(adjacency).wouldFormCycle(sourceId, targetId);
    }

    public PermissionDependencyDeclaration toRow(Long tenantId, String service, DependencyCompiler.Resolution resolution, LocalDateTime now) {        var d = resolution.declaration();
        var row = new PermissionDependencyDeclaration();
        row.setTenantId(tenantId);
        row.setSourceService(service);
        row.setDeclarationKey(d.declarationKey());
        row.setBusinessKey(d.businessKey());
        row.setBusinessKeyHash(SyncKeyCodecUtil.sha256Hex(d.businessKey()));
        row.setDeclarationPayload(normalizer.declarationJson(d));
        row.setSemanticHash(semanticHash(d));
        row.setCompileStatus(resolution.reason() == null
                ? PermissionDependencyDeclaration.COMPILE_STATUS_RESOLVED
                : PermissionDependencyDeclaration.COMPILE_STATUS_REJECTED);
        row.setRejectReason(resolution.reason());
        // 目标操作集合恒写非空 jsonb（列 NOT NULL）：REJECTED 行落空数组，RESOLVED 行为声明展开的目标操作
        row.setRequiredOperationIds(DependencyOperationIds.format(resolution.edges().stream()
                .map(DependencyCompiler.Edge::requiredOperationId).toList()));
        if (!resolution.edges().isEmpty()) {
            DependencyCompiler.Edge edge = resolution.edges().getFirst();
            row.setSourceResourceId(edge.sourceId());
            row.setTargetResourceId(edge.targetId());
            row.setSourceOperationId(edge.sourceOperationId());
        }
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        return row;
    }
    private String semanticHash(DependencyCompiler.Declaration d) {
        return normalizer.declarationSemanticHash(d);
    }

    private List<PermissionDependencyDeclaration> loadScopes(Long tenantId, Set<String> services) {
        List<String> keys = new ArrayList<>(services);
        List<PermissionDependencyDeclaration> result = new ArrayList<>();
        SqlBatches.forEach(keys, batch -> result.addAll(declarationMapper.selectScopes(tenantId, batch)));
        return result;
    }
    /**
     * 资源删除：收缩编译贡献；返回受影响实体（受影响服务新旧边端点并集 ∪ 被删资源 ID），
     * 供调用方定位 AUTO_DEP 重算角色（T-PERM-072）。
     */
    public Set<Long> resourcesDeleted(Long tenantId, List<Long> ids, LocalDateTime now) {
        Set<String> services = new HashSet<>();
        SqlBatches.forEach(ids, batch -> services.addAll(declarationMapper.selectServicesByResourceIds(tenantId, batch)));
        Set<Long> affected = recompileResolved(tenantId, services, now);
        affected.addAll(ids);
        return affected;
    }

    /**
     * 服务删除：清理该服务的依赖发布足迹并返回受影响实体（T-ACCESS-171）。
     * 足迹 = {@code permission_dependency_declaration} 整 Scope、{@code resource_dependency} 编译边与
     * {@code service_manifest_sync} 状态行；受影响实体 = 清理前这些服务编译边的端点，
     * 供调用方定位 AUTO_DEP 重算角色（物化重算在足迹清理之后执行，推导不再经过被删服务的边）。
     */
    public Set<Long> servicesDeleted(Long tenantId, Set<String> serviceCodes, LocalDateTime now) {
        if (serviceCodes == null || serviceCodes.isEmpty()) return new HashSet<>();
        Set<Long> affected = new HashSet<>();
        for (ResourceDependency edge : edgeMapper.selectByTenantId(tenantId)) {
            if (serviceCodes.contains(edge.getOwnerServiceCode())) {
                affected.add(edge.getResourceEntityId());
                affected.add(edge.getDependsOnResourceEntityId());
            }
        }
        List<String> services = serviceCodes.stream().sorted().toList();
        SqlBatches.forEach(services, batch -> {
            declarationMapper.softDeleteByServices(tenantId, batch, now);
            edgeMapper.softDeleteByOwnerServices(tenantId, batch, now);
            stateMapper.softDeleteByServices(tenantId, batch, now);
        });
        return affected;
    }

    /**
     * 操作蕴含边增删定位面（T-ACCESS-172）：蕴含边变更不改变依赖声明的编译状态与编译边，
     * 仅改变该类型源资源触发出边时的操作覆盖判定。直接返回编译图中源资源属于该类型的实体集合，
     * 供调用方定向重算受影响角色 AUTO_DEP，不重写编译图、不标记 service_manifest_sync.is_dirty。
     */
    public Set<Long> selectAffectedEntitiesForImplicationChange(Long tenantId, Integer resourceType) {
        if (resourceType == null) return Set.of();
        return new LinkedHashSet<>(edgeMapper.selectSourceEntityIdsBySourceResourceType(tenantId, resourceType));
    }

    /**
     * 类型/所有权/操作定义变更：重编译受影响声明并替换图；返回受影响实体
     * （受影响服务新旧边端点并集），供调用方定位 AUTO_DEP 重算角色（T-PERM-072）。
     */
    public Set<Long> typesChanged(Long tenantId, Set<String> typeCodes, boolean deleted, LocalDateTime now) {
        List<String> keys = new ArrayList<>(typeCodes);
        Set<String> services = new HashSet<>();
        SqlBatches.forEach(keys, batch -> {
            services.addAll(declarationMapper.selectServicesByTypes(tenantId, batch));
            if (deleted) declarationMapper.softDeleteTypes(tenantId, batch, now);
        });
        return recompileResolved(tenantId, services, now);
    }
    /** 仅重判已成功贡献；REJECTED 保留原状态，须由所属服务重发恢复。返回受影响实体集合。 */
    private Set<Long> recompileResolved(Long tenantId, Set<String> services, LocalDateTime now) {
        if (services.isEmpty()) return new HashSet<>();
        var existing = loadScopes(tenantId, services);
        Map<String, List<DependencyCompiler.Declaration>> active = new HashMap<>();
        Map<String, Map<String, PermissionDependencyDeclaration>> byService = new HashMap<>();
        for (var row : existing) {
            byService.computeIfAbsent(row.getSourceService(), k -> new HashMap<>()).put(row.getBusinessKey(), row);
            if (PermissionDependencyDeclaration.COMPILE_STATUS_RESOLVED.equals(row.getCompileStatus())) {
                active.computeIfAbsent(row.getSourceService(), k -> new ArrayList<>())
                        .add(normalizer.readDeclaration(row.getDeclarationPayload()));
            }
        }
        Input input = loadInputs(tenantId, active.values().stream().flatMap(List::stream).toList());
        // 受影响实体=受影响服务旧边端点 ∪ 重编译后新边端点（T-PERM-072 物化重算定位面）
        Set<Long> affectedEntities = new HashSet<>();
        input.existingEdges().stream()
                .filter(e -> services.contains(e.getOwnerServiceCode()))
                .forEach(e -> {
                    affectedEntities.add(e.getResourceEntityId());
                    affectedEntities.add(e.getDependsOnResourceEntityId());
                });
        Map<String, List<DependencyCompiler.Edge>> graphs = new HashMap<>();
        List<PermissionDependencyDeclaration> changes = new ArrayList<>();
        for (String service : services.stream().sorted().toList()) {
            var result = compileInMemory(service, active.getOrDefault(service, List.of()), byService.getOrDefault(service, Map.of()), input);
            result.declarations().forEach(r -> changes.add(toRow(tenantId, service, r, now)));
            graphs.put(service, result.edges());
            result.edges().forEach(edge -> {
                affectedEntities.add(edge.sourceId());
                affectedEntities.add(edge.targetId());
            });
        }
        SqlBatches.forEach(changes, batch -> {
            if (declarationMapper.saveAll(batch) != batch.size()) throw failure("lifecycle declaration write count mismatch");
        });
        replaceGraphs(tenantId, graphs, now);
        List<String> keys = new ArrayList<>(services);
        SqlBatches.forEach(keys, batch -> {
            stateMapper.markDirtyScopes(tenantId, batch);
            edgeMapper.refreshCompiledScopeDescriptions(tenantId, batch, now);
        });
        return affectedEntities;
    }
    private SystemException failure(String message) {
        return new SystemException(AccessErrorCode.SYSTEM_INIT_FAILED.getCode(), message);
    }
}
