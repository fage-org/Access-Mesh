package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.enums.GrantSource;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantFacts;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation.DependencyEdge;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantDerivation.Fact;
import cn.ac.fage.accessmesh.access.grant.service.domain.AutoGrantMaterializationDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.kernel.OperationCatalog;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompilationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.DependencyCompiler;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.grant.util.DatabaseExceptionSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 自动授权物化领域服务实现（T-PERM-072）。
 * <p>
 * 一致视图批量装载种子、编译图与操作目录，多角色重算共享图；按角色 ID 升序逐角色
 * 完整重算 desired 并与 actual 精确 diff（完整事实键 = 资源 + 操作 ID + 条件身份）。
 * 重算始终从当前全部 MANUAL 种子开始，旧 AUTO_DEP 不作种子；desired 为存续依据，
 * 无来源的自动行同事务删除，独立 MANUAL 行不由物化删除。
 * </p>
 * <p>
 * 停用资源（status = 0）暂停作为传播节点（重构方案 §5.3）：其上的种子不沿出边传播、
 * 也不接收推导事实，启停由入口同事务触发受影响角色重算。不做操作覆盖或条件支配压缩
 * （M2 定案）；条件按推导变体直传保留（含 NULL）。物化行 grant_source=AUTO_DEP、
 * 单操作 ID、can_grant=false、depend_on=NULL、scope_all=false。
 * </p>
 */
@Service
public class AutoGrantMaterializationDomainServiceImpl implements AutoGrantMaterializationDomainService {

    private static final Logger log = LoggerFactory.getLogger(AutoGrantMaterializationDomainServiceImpl.class);

    /** resource_entity.status 停用值（0=停用 1=启用）。 */
    private static final int RESOURCE_STATUS_DISABLED = 0;

    private final RoleResourcePermissionMapper rolePermissionMapper;
    private final AutoGrantDerivation derivation;
    private final DependencyCompilationDomainService compilation;
    private final SubjectDomainService subjectDomainService;
    private final ResourceEntityDomainService resourceEntities;
    private final OperationPermissionDomainService operations;
    private final PermissionConditionDomainService conditionDomainService;
    private final cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService;

    public AutoGrantMaterializationDomainServiceImpl(RoleResourcePermissionMapper rolePermissionMapper,
            AutoGrantDerivation derivation, DependencyCompilationDomainService compilation, SubjectDomainService subjectDomainService,
            ResourceEntityDomainService resourceEntities, OperationPermissionDomainService operations,
            PermissionConditionDomainService conditionDomainService,
            cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService roleGrantVersionDomainService) {
        this.rolePermissionMapper = rolePermissionMapper;
        this.derivation = derivation;
        this.compilation = compilation;
        this.subjectDomainService = subjectDomainService;
        this.resourceEntities = resourceEntities;
        this.operations = operations;
        this.conditionDomainService = conditionDomainService;
        this.roleGrantVersionDomainService = roleGrantVersionDomainService;
    }

    @Override
    public Set<Long> recompute(Long tenantId, Collection<Long> roleIds, Set<Long> inlineRecycleCandidates) {
        LocalDateTime now = LocalDateTime.now();
        Set<Long> candidates = new HashSet<>();
        if (inlineRecycleCandidates != null) {
            candidates.addAll(inlineRecycleCandidates);
        }
        if (roleIds == null || roleIds.isEmpty()) {
            recycleQuietly(tenantId, candidates);
            return Set.of();
        }
        TreeSet<Long> orderedRoleIds = new TreeSet<>(roleIds);
        // 防御层（T-PERM-072 外评 P2）：已删角色的滞留 MANUAL 行不作物种（不推导、不重建），
        // 其 AUTO_DEP 行按 desired 恒空在 diff 中整体回收——正常流删除通道已同事务回收，
        // 此处兜底 DB 直写/历史脏数据形态。
        // 角色维度分批：受影响角色集合与 manifest 条目数无关（一条声明×一个源资源即可波及
        // 全租户持有角色），有效角色与授权行装载同按 SqlBatches 分批防 IN 参数上限
        //（对齐本类 recycleRoleGrants 与 071 大清单先例）
        Set<Long> validRoleIds = new HashSet<>();
        List<RoleResourcePermission> rows = new ArrayList<>();
        SqlBatches.forEach(new ArrayList<>(orderedRoleIds), batch -> {
            validRoleIds.addAll(subjectDomainService
                .selectValidRolesByIds(tenantId, new LinkedHashSet<>(batch)).stream()
                .map(cn.ac.fage.accessmesh.access.role.entity.AbstractRole::getId)
                .collect(java.util.stream.Collectors.toSet()));
            rows.addAll(rolePermissionMapper.selectValidByRoleIds(tenantId, new LinkedHashSet<>(batch)));
        });
        Map<Long, List<RoleResourcePermission>> seedsByRole = new HashMap<>();
        Map<Long, Map<Fact, RoleResourcePermission>> actualAutoByRole = new HashMap<>();
        Set<Long> involvedResourceIds = new LinkedHashSet<>();
        for (RoleResourcePermission row : rows) {
            if (AutoGrantFacts.isAutoDep(row)) {
                actualAutoByRole.computeIfAbsent(row.getAbstractRoleId(), key -> new LinkedHashMap<>())
                    .put(AutoGrantFacts.factOf(row), row);
            } else if (AutoGrantFacts.isSeed(row) && validRoleIds.contains(row.getAbstractRoleId())) {
                seedsByRole.computeIfAbsent(row.getAbstractRoleId(), key -> new ArrayList<>()).add(row);
                involvedResourceIds.add(row.getResourceEntityId());
            }
        }

        List<DependencyEdge> edges = List.of();
        if (!seedsByRole.isEmpty() || !actualAutoByRole.isEmpty()) {
            edges = compilation.loadCompiledEdges(tenantId).stream()
                .map(e -> new DependencyEdge(e.sourceId(), e.targetId(), e.sourceOperationId(), e.requiredOperationId()))
                .toList();
            edges.forEach(edge -> {
                involvedResourceIds.add(edge.sourceId());
                involvedResourceIds.add(edge.targetId());
            });
        }

        Map<Long, Integer> resourceTypes = new HashMap<>();
        // 停用资源（status = 0）暂停作为 AUTO_DEP 传播节点：其上的种子不沿出边传播，也不接收推导事实
        Set<Long> pausedResourceIds = new HashSet<>();
        Map<Integer, OperationCatalog> catalogs = Map.of();
        if (!involvedResourceIds.isEmpty()) {
            List<Long> involved = new ArrayList<>(involvedResourceIds);
            // 分批装载（种子资源 ∪ 全图边端点可超数据库参数上限——对齐 recomputeByResourceEntities 同款修复）
            SqlBatches.forEach(involved, batch -> {
                for (var entity : resourceEntities.selectValidByIds(tenantId, new LinkedHashSet<>(batch))) {
                    resourceTypes.put(entity.getId(), entity.getResourceType());
                    if (Integer.valueOf(RESOURCE_STATUS_DISABLED).equals(entity.getStatus())) {
                        pausedResourceIds.add(entity.getId());
                    }
                }
            });
            if (!edges.isEmpty()) {
                catalogs = operations.selectCatalogsByResourceTypes(tenantId, new HashSet<>(resourceTypes.values()));
            }
        }

        // 共享图索引：同一张编译图逐角色重算只构建一次索引（N 角色×E 边免重复索引构建）
        AutoGrantDerivation.PreparedGraph preparedGraph = derivation.prepareGraph(edges, catalogs, pausedResourceIds);

        Set<Long> changedRoles = new LinkedHashSet<>();
        for (Long roleId : orderedRoleIds) {
            List<RoleResourcePermission> roleSeeds = seedsByRole.getOrDefault(roleId, List.of());
            Map<Fact, RoleResourcePermission> actual = actualAutoByRole.getOrDefault(roleId, Map.of());
            List<Fact> seedFacts = roleSeeds.stream().map(AutoGrantFacts::factOf).toList();
            List<Fact> desiredList = derivation.derive(seedFacts, resourceTypes, preparedGraph).desiredFacts();
            Set<Fact> desired = new HashSet<>(desiredList);

            List<RoleResourcePermission> toInsert = new ArrayList<>();
            for (Fact fact : desired) {
                if (actual.containsKey(fact)) continue;
                Integer resourceType = resourceTypes.get(fact.resourceEntityId());
                // 实体已软删（防御面：资源删除触发面同事务收缩编译贡献后推导不可达；历史脏数据跳过）
                if (resourceType == null) continue;
                toInsert.add(toRow(tenantId, roleId, fact, resourceType, now));
            }
            List<Long> toDeleteIds = new ArrayList<>();
            Set<Long> toDeleteConditions = new HashSet<>();
            for (var entry : actual.entrySet()) {
                if (!desired.contains(entry.getKey())) {
                    toDeleteIds.add(entry.getValue().getId());
                    if (entry.getValue().getConditionId() != null) {
                        toDeleteConditions.add(entry.getValue().getConditionId());
                    }
                }
            }
            if (toInsert.isEmpty() && toDeleteIds.isEmpty()) continue;

            changedRoles.add(roleId);
            insertBatch(tenantId, toInsert);
            softDeleteBatch(tenantId, toDeleteIds, now);
            candidates.addAll(toDeleteConditions);
        }

        recycleQuietly(tenantId, candidates);
        // AUTO_DEP 行真实增删的角色同事务递增授权版本（T-ACCESS-171）：依赖重编译、资源删除收缩等
        // 不经 apply-grant-plan 的改权路径由此携带版本；无 diff 的角色不动
        if (!changedRoles.isEmpty()) {
            roleGrantVersionDomainService.incrementAll(tenantId, changedRoles);
        }
        return changedRoles;
    }

    @Override
    public Set<Long> recomputeByResourceEntities(Long tenantId, Collection<Long> resourceEntityIds) {
        if (resourceEntityIds == null || resourceEntityIds.isEmpty()) {
            return Set.of();
        }
        // 分批定位受影响角色（对齐 071 大清单先例——大 scope 清理的实体集可能超出数据库参数上限）
        List<Long> orderedIds = new ArrayList<>(resourceEntityIds);
        Set<Long> roleIds = new LinkedHashSet<>();
        SqlBatches.forEach(orderedIds,
                batch -> roleIds.addAll(rolePermissionMapper.selectRoleIdsByResourceIds(tenantId, batch)));
        return recompute(tenantId, roleIds, Set.of());
    }

    @Override
    public Set<Long> recomputeForResourceStatusChange(Long tenantId, Collection<Long> resourceEntityIds) {
        if (resourceEntityIds == null || resourceEntityIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> statusChanged = new LinkedHashSet<>(resourceEntityIds);
        Map<Long, Set<Long>> predecessors = new HashMap<>();
        Set<Long> graphNodes = new HashSet<>();
        for (DependencyCompiler.Edge edge : compilation.loadCompiledEdges(tenantId)) {
            predecessors.computeIfAbsent(edge.targetId(), key -> new LinkedHashSet<>()).add(edge.sourceId());
            graphNodes.add(edge.sourceId());
            graphNodes.add(edge.targetId());
        }
        // 编译图上没有边触及的资源不是传播节点（如尚无依赖声明的同步资源）：启停不影响任何推导
        if (Collections.disjoint(statusChanged, graphNodes)) {
            return Set.of();
        }
        Set<Long> visited = new HashSet<>(statusChanged);
        Set<Long> upstream = new LinkedHashSet<>();
        Deque<Long> pending = new ArrayDeque<>(statusChanged);
        while (!pending.isEmpty()) {
            for (Long previous : predecessors.getOrDefault(pending.poll(), Set.of())) {
                if (visited.add(previous)) {
                    upstream.add(previous);
                    pending.add(previous);
                }
            }
        }
        // 受影响角色 = 持有本资源授权行的角色（其上的种子暂停/恢复沿出边传播）
        // ∪ 持有其全部上游资源（编译图上可达本资源）授权行的角色：停用期间上游角色的推导事实
        // 不在本资源上（暂停节点不接收事实），只按本资源反查授权行会漏掉暂停/恢复传播的角色。
        // 两路角色并集只重算一次（同一角色可能同时持有本资源与上游资源的授权行）
        Set<Long> roleIds = new LinkedHashSet<>();
        SqlBatches.forEach(new ArrayList<>(statusChanged),
                batch -> roleIds.addAll(rolePermissionMapper.selectRoleIdsByResourceIds(tenantId, batch)));
        SqlBatches.forEach(new ArrayList<>(upstream),
                batch -> roleIds.addAll(rolePermissionMapper.selectRoleIdsByResourceIds(tenantId, batch)));
        if (roleIds.isEmpty()) {
            return Set.of();
        }
        return recompute(tenantId, roleIds, Set.of());
    }

    @Override
    public void recycleRoleGrants(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        List<RoleResourcePermission> rows = new ArrayList<>();
        List<Long> orderedRoleIds = new ArrayList<>(roleIds);
        SqlBatches.forEach(orderedRoleIds, batch ->
                rows.addAll(rolePermissionMapper.selectValidByRoleIds(tenantId, new LinkedHashSet<>(batch))));
        if (rows.isEmpty()) {
            return;
        }
        Set<Long> inlineCandidates = new HashSet<>();
        List<Long> rowIds = new ArrayList<>(rows.size());
        for (RoleResourcePermission row : rows) {
            rowIds.add(row.getId());
            if (row.getConditionId() != null) {
                inlineCandidates.add(row.getConditionId());
            }
        }
        softDeleteBatch(tenantId, rowIds, now);
        recycleQuietly(tenantId, inlineCandidates);
    }

    private RoleResourcePermission toRow(Long tenantId, Long roleId, Fact fact, Integer resourceType, LocalDateTime now) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setTenantId(tenantId);
        row.setAbstractRoleId(roleId);
        row.setResourceEntityId(fact.resourceEntityId());
        row.setOperationPermissionId(fact.operationPermissionId());
        row.setResourceType(resourceType);
        row.setDependOn(null);
        row.setScopeAll(false);
        row.setCanGrant(false);
        row.setConditionId(fact.conditionId());
        row.setGrantSource(GrantSource.AUTO_DEP.getValue());
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        row.setDeleteFlag(0L);
        return row;
    }

    private void insertBatch(Long tenantId, List<RoleResourcePermission> rows) {
        SqlBatches.forEach(rows, batch -> {
            try {
                if (rolePermissionMapper.insertBatch(batch) != batch.size()) {
                    throw new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(),
                        "AUTO_DEP create count does not match the derived plan");
                }
            } catch (DataIntegrityViolationException exception) {
                if (DatabaseExceptionSupport.isUniqueViolation(exception, "uk_role_resource_permission")) {
                    throw new BizException(AccessErrorCode.DIRECT_PERMISSION_CONFLICT.getCode(),
                        "AUTO_DEP row conflicts with an existing permission of the same fact key");
                }
                throw exception;
            }
        });
    }

    private void softDeleteBatch(Long tenantId, List<Long> ids, LocalDateTime now) {
        SqlBatches.forEach(ids, batch -> {
            int affected = rolePermissionMapper.softDeleteBatch(tenantId, batch, now);
            if (affected != batch.size()) {
                throw new BizException(AccessErrorCode.PERMISSION_NOT_FOUND.getCode(),
                    "AUTO_DEP remove count does not match the derived plan");
            }
        });
    }

    private void recycleQuietly(Long tenantId, Set<Long> candidates) {
        if (candidates.isEmpty()) return;
        Set<Long> recycled = conditionDomainService.recycleOrphanInlineConditions(tenantId, candidates);
        if (!recycled.isEmpty()) {
            log.info("AUTO_DEP recompute recycled {} orphan inline condition(s)", recycled.size());
        }
    }
}
