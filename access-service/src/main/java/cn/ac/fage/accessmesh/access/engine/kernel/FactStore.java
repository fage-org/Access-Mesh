package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper.OperationSetEntry;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.projection.PermConstants;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveKey;
import cn.ac.fage.accessmesh.access.resource.dto.req.ResourceResolveRequest;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceEntity;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 共享内核组件③：引擎全部数据读取的唯一出口（批量查库、缓存读写与请求内去重）。
 * <p>
 * 无单例运行态、不声明独立事务；返回原始事实 {@link GrantFact}，不缓存某项过滤后的候选。
 * 同一次执行内的读取记忆存放在 {@link RunContext}，执行结束即释放。
 * 授权行的点查按「角色 × 能命中目标的操作 ID 集合 × 资源实体」精确下推（配合
 * {@code operation_permission_id IN (...)} 索引）；按角色的整份授权清单只在调用方显式给出
 * {@link ReadMode} 时读取，{@code ROLE_PERM_SNAPSHOT} 缓存只在 {@link ReadMode#CACHED_SNAPSHOT}
 * 下读写。
 * </p>
 */
public final class FactStore {
    private final TypeResolutionService types;
    private final OperationPermissionDomainService operations;
    private final ResourceEntityDomainService resources;
    private final AbstractRoleMapper roles;
    private final RoleResourcePermissionMapper grants;
    private final ResourceEntityMapper resourceMapper;
    private final CacheService cache;
    private final RolePermEntryMapper entries;

    public FactStore(TypeResolutionService types, OperationPermissionDomainService operations,
                     ResourceEntityDomainService resources, AbstractRoleMapper roles,
                     RoleResourcePermissionMapper grants, ResourceEntityMapper resourceMapper,
                     CacheService cache, RolePermEntryMapper entries) {
        this.types = Objects.requireNonNull(types);
        this.operations = Objects.requireNonNull(operations);
        this.resources = Objects.requireNonNull(resources);
        this.roles = Objects.requireNonNull(roles);
        this.grants = Objects.requireNonNull(grants);
        this.resourceMapper = Objects.requireNonNull(resourceMapper);
        this.cache = Objects.requireNonNull(cache);
        this.entries = Objects.requireNonNull(entries);
    }

    RolePermEntryMapper entries() {
        return entries;
    }

    // ===== 身份解析：类型、操作、资源 =====

    /** 资源类型码 → 类型值；走 {@code TYPE_VALUE} 缓存的批量解析，同一次执行内每个码只解析一次。 */
    public Map<String, Integer> resolveTypes(RunContext run, Set<String> codes) {
        RunContext.Memory memory = run.memory();
        Set<String> requested = nonNull(codes);
        Set<String> missing = missing(requested, memory.typeValues);
        if (!missing.isEmpty()) {
            Map<String, Integer> loaded = types.batchResolveTypeValuesCached(run.tenantId(), "resource_type", missing);
            missing.forEach(code -> memory.typeValues.put(code, Optional.ofNullable(loaded.get(code))));
        }
        return present(memory.typeValues, requested);
    }

    /** 类型值 → 资源类型码；走 {@code TYPE_CODE} 缓存的批量解析，同一次执行内每个值只解析一次。 */
    public Map<Integer, String> typeCodes(RunContext run, Set<Integer> values) {
        RunContext.Memory memory = run.memory();
        Set<Integer> requested = nonNull(values);
        Set<Integer> missing = missing(requested, memory.typeCodes);
        if (!missing.isEmpty()) {
            Map<Integer, String> loaded = types.batchResolveTypeCodesCached(run.tenantId(), "resource_type", missing);
            missing.forEach(value -> memory.typeCodes.put(value, Optional.ofNullable(loaded.get(value))));
        }
        return present(memory.typeCodes, requested);
    }

    /**
     * 请求内按资源类型装载操作目录（操作定义 + 蕴含边传递闭包，每次新鲜库读、不缓存）。
     * 空目录也记忆，同一次执行同类型只读一次；全部分块成功后才发布记忆，异常不伪装成空目录。
     */
    public Map<Integer, OperationCatalog> catalogs(RunContext run, Set<Integer> requestedTypes) {
        RunContext.Memory memory = run.memory();
        Set<Integer> requested = nonNull(requestedTypes);
        Set<Integer> missing = missing(requested, memory.catalogs);
        if (!missing.isEmpty()) {
            Map<Integer, OperationCatalog> loaded = new LinkedHashMap<>();
            SqlBatches.forEach(List.copyOf(missing), batch -> {
                Map<Integer, OperationCatalog> chunk = operations.selectCatalogsByResourceTypes(
                    run.tenantId(), new LinkedHashSet<>(batch));
                if (chunk != null) loaded.putAll(chunk);
            });
            missing.forEach(type -> memory.catalogs.put(type,
                loaded.getOrDefault(type, OperationCatalog.empty(type))));
        }
        return subset(memory.catalogs, requested);
    }

    /** 完整数据库类型目录（目录装载顺序）；判定与展示都从这里取同源定义。 */
    public Map<Integer, List<OperationDefinition>> definitions(RunContext run, Set<Integer> requestedTypes) {
        Map<Integer, List<OperationDefinition>> result = new LinkedHashMap<>();
        catalogs(run, requestedTypes).forEach((type, catalog) ->
            result.put(type, List.copyOf(catalog.operations().values())));
        return Collections.unmodifiableMap(result);
    }

    /** 解析类型—操作配对；只认数据库里的操作定义，不从类型缓存反向认定操作存在。 */
    public Map<TypeOperation, OperationDefinition> resolveOperations(RunContext run, Set<TypeOperation> keys) {
        RunContext.Memory memory = run.memory();
        Set<TypeOperation> requested = nonNull(keys);
        Set<TypeOperation> missing = missing(requested, memory.operationKeys);
        if (!missing.isEmpty()) {
            Set<String> codes = missing.stream().map(TypeOperation::resourceTypeCode).collect(Collectors.toSet());
            Map<String, Integer> resolved = resolveTypes(run, codes);
            Map<Integer, List<OperationDefinition>> definitions = definitions(run, new LinkedHashSet<>(resolved.values()));
            for (TypeOperation key : missing) {
                List<OperationDefinition> bucket = definitions.getOrDefault(resolved.get(key.resourceTypeCode()), List.of());
                memory.operationKeys.put(key, bucket.stream().filter(op -> op.code().equals(key.operationCode())).findFirst());
            }
        }
        return present(memory.operationKeys, requested);
    }

    /** 业务编码 → 资源实体 ID；保留完整配对（类型 × 编码 × 编码类型），SQL 装载的笛卡尔超集不改变配对。 */
    public Map<ResourceResolveKey, Long> resolveResources(RunContext run, List<ResourceResolveRequest> requests) {
        RunContext.Memory memory = run.memory();
        Set<ResourceResolveKey> unique = requests.stream().map(ResourceResolveRequest::toKey)
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Set<ResourceResolveKey> missing = missing(unique, memory.resourceIds);
        if (!missing.isEmpty()) {
            Map<String, Integer> typeValues = resolveTypes(run, missing.stream()
                .map(ResourceResolveKey::resourceTypeCode).collect(Collectors.toSet()));
            List<ResourceResolveKey> resolvable = missing.stream().filter(key -> typeValues.containsKey(key.resourceTypeCode())).toList();
            Map<ResourceIdentity, Long> loaded = new LinkedHashMap<>();
            SqlBatches.forEach(resolvable, batch -> {
                Set<Integer> resourceTypes = batch.stream().map(key -> typeValues.get(key.resourceTypeCode())).collect(Collectors.toSet());
                Set<String> codes = batch.stream().map(ResourceResolveKey::resourceCode).collect(Collectors.toSet());
                Set<String> codeTypes = batch.stream().map(key -> defaultCodeType(key.codeType())).collect(Collectors.toSet());
                resources.selectByTypesAndCodesAndCodeTypes(run.tenantId(), resourceTypes, codes, codeTypes)
                    .forEach(row -> loaded.put(new ResourceIdentity(row.getResourceType(),
                        row.getCode(), defaultCodeType(row.getCodeType())), row.getId()));
            });
            missing.forEach(key -> {
                Integer type = typeValues.get(key.resourceTypeCode());
                Long id = type == null ? null : loaded.get(new ResourceIdentity(type,
                    key.resourceCode(), defaultCodeType(key.codeType())));
                memory.resourceIds.put(key, Optional.ofNullable(id));
            });
        }
        return present(memory.resourceIds, unique);
    }

    // 引擎装载/匹配键与 TypeResolution 同源归一（空白→default、trim）：check/batch-check 的 ByCode 身份
    // 与 queryScopes 的主资源解析均经本装载路径，带空白入参命中归一后的行
    private static String defaultCodeType(String codeType) {
        return codeType == null || codeType.isBlank() ? PermConstants.CodeType.DEFAULT : codeType.trim();
    }

    /** 资源描述读取；与判定无关，未找到的 ID 同样记忆。 */
    public Map<Long, ResourceDescription> resourceDescriptions(RunContext run, Set<Long> ids) {
        RunContext.Memory memory = run.memory();
        Set<Long> requested = nonNull(ids);
        Set<Long> missing = missing(requested, memory.resourceDescriptions);
        if (!missing.isEmpty()) {
            List<ResourceEntity> loaded = new ArrayList<>();
            SqlBatches.forEach(List.copyOf(missing), batch -> loaded.addAll(
                resources.selectValidByIds(run.tenantId(), new LinkedHashSet<>(batch))));
            rememberRows(memory.resourceDescriptions, missing, loaded, ResourceEntity::getId);
        }
        return present(memory.resourceDescriptions, requested).entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, entry -> ResourceDescription.from(entry.getValue()),
                (a, b) -> a, LinkedHashMap::new));
    }

    /** 角色描述读取；与判定无关，未找到的 ID 同样记忆。 */
    public Map<Long, RoleDescription> roleDescriptions(RunContext run, Set<Long> ids) {
        RunContext.Memory memory = run.memory();
        Set<Long> requested = nonNull(ids);
        Set<Long> missing = missing(requested, memory.roleDescriptions);
        if (!missing.isEmpty()) {
            List<AbstractRole> loaded = new ArrayList<>();
            SqlBatches.forEach(List.copyOf(missing), batch -> loaded.addAll(
                roles.selectValidByIds(run.tenantId(), new LinkedHashSet<>(batch))));
            rememberRows(memory.roleDescriptions, missing, loaded, AbstractRole::getId);
        }
        return present(memory.roleDescriptions, requested).entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, entry -> RoleDescription.from(entry.getValue()),
                (a, b) -> a, LinkedHashMap::new));
    }

    // ===== 授权事实读取 =====

    /**
     * 主体全部角色的整份授权清单，按角色迭代顺序拼接。
     * <p>
     * {@link ReadMode#FRESH_DB} 直查数据库，不读也不回填快照；{@link ReadMode#CACHED_SNAPSHOT}
     * 先批量读 {@code ROLE_PERM_SNAPSHOT}，未命中的角色回源数据库并按读取起点的剩余 TTL 回填
     * （空清单同样回填，防穿透）。快照里只保存原始行，评估后的结果不进缓存。
     * </p>
     */
    public List<GrantFact> listGrants(RunContext run, ReadMode mode) {
        RunContext.Memory memory = run.memory();
        Map<Long, List<GrantFact>> lists = memory.listsByRole.computeIfAbsent(mode, ignored -> new LinkedHashMap<>());
        Set<Long> requested = new LinkedHashSet<>(run.roles());
        Set<Long> unloaded = missing(requested, lists);
        if (!unloaded.isEmpty()) {
            if (mode == ReadMode.FRESH_DB) {
                List<RoleResourcePermission> loaded = loadRoleRows(run, unloaded);
                Map<Long, List<GrantFact>> buckets = new LinkedHashMap<>();
                unloaded.forEach(role -> buckets.put(role, new ArrayList<>()));
                loaded.forEach(row -> buckets.get(row.getAbstractRoleId()).add(databaseFact(memory, row)));
                buckets.forEach((role, facts) -> lists.put(role, List.copyOf(facts)));
            } else {
                readRoleSnapshots(run, unloaded, lists, memory);
            }
        }
        return requested.stream().flatMap(role -> lists.get(role).stream()).toList();
    }

    private List<RoleResourcePermission> loadRoleRows(RunContext run, Set<Long> roleIds) {
        List<RoleResourcePermission> loaded = new ArrayList<>();
        SqlBatches.forEach(List.copyOf(roleIds), batch -> loaded.addAll(
            checkedGrantRows(run, grants.selectValidByRoleIds(run.tenantId(), new LinkedHashSet<>(batch)))));
        return loaded;
    }

    private void readRoleSnapshots(RunContext run, Set<Long> unloaded, Map<Long, List<GrantFact>> lists,
                                   RunContext.Memory memory) {
        Map<Long, List<RolePermEntry>> cached = cache.getBatch(
            AccessCacheCatalog.ROLE_PERM_SNAPSHOT, run.tenantId(), unloaded);
        Set<Long> misses = new LinkedHashSet<>();
        unloaded.forEach(role -> {
            List<RolePermEntry> hit = cached.get(role);
            if (hit == null) {
                misses.add(role);
            } else {
                run.budget().grants(hit.size());
                lists.put(role, hit.stream().map(GrantFact::from).toList());
            }
        });
        if (misses.isEmpty()) return;
        CacheReadToken<List<RolePermEntry>> snapshotToken = cache.beginRead(AccessCacheCatalog.ROLE_PERM_SNAPSHOT);
        List<RoleResourcePermission> loaded = loadRoleRows(run, misses);
        Map<Long, List<RolePermEntry>> refill = new LinkedHashMap<>();
        misses.forEach(role -> refill.put(role, new ArrayList<>()));
        loaded.forEach(row -> refill.get(row.getAbstractRoleId()).add(entries.toEntry(row)));
        refill.replaceAll((role, values) -> List.copyOf(values));
        cache.putBatch(snapshotToken, run.tenantId(), refill);
        refill.forEach((role, values) -> lists.put(role, values.stream().map(GrantFact::from).toList()));
    }

    /** 类型级授权行（scope_all），按「角色 × 能命中目标的操作 ID 集合」精确下推。 */
    public List<GrantFact> scopeGrants(RunContext run, Map<Integer, Set<Long>> operationIds) {
        return targetGrants(run, Set.of(), operationIds, true);
    }

    /** 实例授权行，按「角色 × 资源实体 × 能命中目标的操作 ID 集合」精确下推。 */
    public List<GrantFact> instanceGrants(RunContext run, Set<Long> entityIds, Map<Integer, Set<Long>> operationIds) {
        return targetGrants(run, entityIds, operationIds, false);
    }

    /**
     * 准入候选读取：按角色的 ALL 与实例原行一次装载，不读写角色快照。
     * operationIds 为「资源类型 → 能命中目标操作的授权操作 ID 集合」（含目标自身，按蕴含边闭包展开）。
     */
    public List<GrantFact> admissionGrants(RunContext run, Map<Integer, Set<Long>> operationIds) {
        if (run.roles().isEmpty() || operationIds.isEmpty()) return List.of();
        RunContext.Memory memory = run.memory();
        Map<Integer, Set<Long>> validOperations = validOperations(operationIds);
        if (validOperations.isEmpty()) return List.of();
        Map<Long, GrantFact> loaded = new LinkedHashMap<>();
        List<List<OperationSetEntry>> batches = operationBatches(validOperations);
        SqlBatches.forEach(List.copyOf(run.roles()), roleBatch -> batches.forEach(operationBatch ->
            checkedGrantRows(run, grants.selectAdmissionCandidatesByTypeOperations(run.tenantId(),
                    new LinkedHashSet<>(roleBatch), operationBatch))
                .forEach(row -> loaded.putIfAbsent(row.getId(), databaseFact(memory, row)))));
        return List.copyOf(loaded.values());
    }

    /** 准入子行的父行（单层结构核查用）。 */
    public Map<Long, GrantFact> admissionParents(RunContext run, Set<Long> ids) {
        RunContext.Memory memory = run.memory();
        Set<Long> missing = missing(nonNull(ids), memory.admissionParents);
        SqlBatches.forEach(List.copyOf(missing), batch -> checkedGrantRows(run, grants.selectAdmissionParentsByIds(
                run.tenantId(), new LinkedHashSet<>(batch))).forEach(row ->
                    memory.admissionParents.put(row.getId(), Optional.of(databaseFact(memory, row)))));
        missing.forEach(id -> memory.admissionParents.putIfAbsent(id, Optional.empty()));
        return present(memory.admissionParents, nonNull(ids));
    }

    private List<GrantFact> targetGrants(RunContext run, Set<Long> entityIds,
                                         Map<Integer, Set<Long>> operationIds, boolean scopeAll) {
        RunContext.Memory memory = run.memory();
        Set<Long> roleSet = new LinkedHashSet<>(run.roles());
        Set<Long> entitySet = nonNull(entityIds);
        Map<Integer, Set<Long>> validOperations = validOperations(operationIds);
        if (roleSet.isEmpty() || validOperations.isEmpty() || (!scopeAll && entitySet.isEmpty())) return List.of();
        GrantLoad key = new GrantLoad(scopeAll, Set.copyOf(roleSet), Set.copyOf(entitySet), Map.copyOf(validOperations));
        if (!memory.targetLoads.containsKey(key)) {
            List<RoleResourcePermission> loaded = new ArrayList<>();
            List<List<OperationSetEntry>> batches = operationBatches(validOperations);
            SqlBatches.forEach(List.copyOf(roleSet), roleBatch -> batches.forEach(operationBatch -> {
                Set<Long> batchRoles = new LinkedHashSet<>(roleBatch);
                if (scopeAll) {
                    loaded.addAll(checkedGrantRows(run, grants.selectScopeAllPermsByOperationsBatch(
                        run.tenantId(), batchRoles, operationBatch)));
                } else {
                    SqlBatches.forEach(List.copyOf(entitySet), entityBatch -> loaded.addAll(checkedGrantRows(run,
                        grants.selectInstancePermsByOperationsBatch(run.tenantId(), batchRoles,
                            new LinkedHashSet<>(entityBatch), operationBatch))));
                }
            }));
            // 分块只负责装载；候选全部就绪后才交给调用方选择与求值，不在分块内评估或短路
            Map<Long, GrantFact> facts = new LinkedHashMap<>();
            loaded.forEach(row -> facts.putIfAbsent(row.getId(), databaseFact(memory, row)));
            memory.targetLoads.put(key, List.copyOf(facts.values()));
        }
        return memory.targetLoads.get(key);
    }

    /** 同一次点查装载的记忆键：读取方式 × 角色 × 资源实体 × 操作 ID 集合。 */
    record GrantLoad(boolean scopeAll, Set<Long> roles, Set<Long> entities, Map<Integer, Set<Long>> operationIds) {}

    private static Map<Integer, Set<Long>> validOperations(Map<Integer, Set<Long>> operationIds) {
        Map<Integer, Set<Long>> validOperations = new LinkedHashMap<>();
        operationIds.forEach((type, ids) -> {
            if (type != null && ids != null && !ids.isEmpty()) validOperations.put(type, ids);
        });
        return validOperations;
    }

    /**
     * 按绑定参数预算切分「资源类型 × 覆盖操作 ID 集合」条目：单条 SQL 的操作 ID 绑定数不超过
     * {@link SqlBatches#BATCH_SIZE}（同一类型的 ID 超限时拆成多条 OR 条目，语义等价）。
     */
    private static List<List<OperationSetEntry>> operationBatches(Map<Integer, Set<Long>> operationIds) {
        List<OperationSetEntry> entries = new ArrayList<>();
        operationIds.forEach((type, ids) -> {
            List<Long> values = List.copyOf(ids);
            for (int offset = 0; offset < values.size(); offset += SqlBatches.BATCH_SIZE) {
                entries.add(new OperationSetEntry(type,
                    new LinkedHashSet<>(values.subList(offset, Math.min(offset + SqlBatches.BATCH_SIZE, values.size())))));
            }
        });
        List<List<OperationSetEntry>> batches = new ArrayList<>();
        List<OperationSetEntry> current = new ArrayList<>();
        int budget = 0;
        for (OperationSetEntry entry : entries) {
            int size = entry.operationIds().size();
            if (budget + size > SqlBatches.BATCH_SIZE && !current.isEmpty()) {
                batches.add(current);
                current = new ArrayList<>();
                budget = 0;
            }
            current.add(entry);
            budget += size;
        }
        if (!current.isEmpty()) batches.add(current);
        return batches;
    }

    private GrantFact databaseFact(RunContext.Memory memory, RoleResourcePermission row) {
        return memory.databaseFacts.computeIfAbsent(row.getId(), ignored -> GrantFact.from(entries.toEntry(row)));
    }

    // ===== 资源树闭包 =====

    /** 目标自身加同类型祖先链（判定面继承）；只为请求继承的目标合批查询，空结果仍保留自身并记忆。 */
    public Map<Long, Set<Long>> ancestorClosures(RunContext run, Set<Long> targets) {
        RunContext.Memory memory = run.memory();
        Set<Long> missing = missing(nonNull(targets), memory.ancestorClosures);
        if (!missing.isEmpty()) {
            Map<Long, Set<Long>> loaded = new LinkedHashMap<>();
            run.budget().closures(missing.size());
            missing.forEach(id -> loaded.put(id, new LinkedHashSet<>(Set.of(id))));
            SqlBatches.forEach(List.copyOf(missing), batch -> resourceMapper.selectSelfAndAncestorClosureBatch(
                    run.tenantId(), new LinkedHashSet<>(batch)).forEach(row -> {
                Set<Long> closure = loaded.get(row.getTargetId());
                if (closure != null && row.getClosureId() != null && !closure.contains(row.getClosureId())) {
                    run.budget().closures(1);
                    closure.add(row.getClosureId());
                }
            }));
            loaded.forEach((id, closure) -> memory.ancestorClosures.put(id, Set.copyOf(closure)));
        }
        return subset(memory.ancestorClosures, nonNull(targets));
    }

    /** 展示后代；按源资源记忆空集合，禁止把 scopeAll 展开成全表。 */
    public Map<Long, Set<Long>> descendantClosures(RunContext run, Set<Long> targets) {
        RunContext.Memory memory = run.memory();
        Set<Long> missing = missing(nonNull(targets), memory.descendantClosures);
        if (!missing.isEmpty()) {
            Map<Long, Set<Long>> loaded = new LinkedHashMap<>();
            missing.forEach(id -> loaded.put(id, new LinkedHashSet<>()));
            SqlBatches.forEach(List.copyOf(missing), batch -> resourceMapper.selectDescendantIdsBatch(
                    run.tenantId(), new LinkedHashSet<>(batch)).forEach(row -> {
                Set<Long> descendants = loaded.get(row.getResourceId());
                if (descendants != null && row.getDescendantId() != null
                    && !row.getResourceId().equals(row.getDescendantId()) && !descendants.contains(row.getDescendantId())) {
                    run.budget().closures(1);
                    descendants.add(row.getDescendantId());
                }
            }));
            loaded.forEach((id, descendants) -> memory.descendantClosures.put(id, Set.copyOf(descendants)));
        }
        return subset(memory.descendantClosures, nonNull(targets));
    }

    // ===== 通用记忆工具 =====

    private static <T> List<T> checkedGrantRows(RunContext run, List<T> rows) {
        run.budget().checkpoint();
        run.budget().grants(rows.size());
        return rows;
    }

    private static <K, V> void rememberRows(Map<K, Optional<V>> memory, Set<K> requested,
                                           List<V> rows, Function<V, K> key) {
        rows.forEach(row -> memory.putIfAbsent(key.apply(row), Optional.of(row)));
        requested.forEach(id -> memory.putIfAbsent(id, Optional.empty()));
    }

    private static <K> Set<K> nonNull(Set<K> keys) {
        if (keys == null) return Set.of();
        return keys.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static <K> Set<K> missing(Set<K> requested, Map<K, ?> memory) {
        Set<K> result = new LinkedHashSet<>(requested);
        result.removeAll(memory.keySet());
        return result;
    }

    private static <K, V> Map<K, V> subset(Map<K, V> memory, Set<K> requested) {
        Map<K, V> result = new LinkedHashMap<>();
        requested.forEach(key -> result.put(key, memory.get(key)));
        return Collections.unmodifiableMap(result);
    }

    private static <K, V> Map<K, V> present(Map<K, Optional<V>> memory, Set<K> requested) {
        Map<K, V> result = new LinkedHashMap<>();
        requested.forEach(key -> memory.get(key).ifPresent(value -> result.put(key, value)));
        return Collections.unmodifiableMap(result);
    }

    /** 内存精确匹配用字段元组；code/codeType 可含冒号，不能用跨层编码字符串作身份键。 */
    private record ResourceIdentity(Integer resourceType, String code, String codeType) {}
}
