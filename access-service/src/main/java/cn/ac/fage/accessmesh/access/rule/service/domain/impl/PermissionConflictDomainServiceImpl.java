package cn.ac.fage.accessmesh.access.rule.service.domain.impl;

import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.rule.enums.ConflictType;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConflictRuleMapper;
import cn.ac.fage.accessmesh.access.engine.core.BatchPermMutexEvaluator;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 权限冲突领域服务实现类
 * <p>
 * 提供权限冲突检测和处理功能。
 * 支持两种冲突类型：
 * - ROLE_MUTEX（角色互斥）：两个角色不能同时拥有，发生冲突时同时移除——
 *   S/H-D 全命中确定化（T-PERM-083，2026-09-25 拍板）：对原始集一次算全部命中对、
 *   端点并集一次删净，顺序无关、无图连通传递删除
 * - PERM_MUTEX（权限互斥）：两个操作权限不能同时授予，发生冲突时同时移除——
 *   批量评估器 {@link BatchPermMutexEvaluator} 唯一实现（真实命中规则 AND 判定直返、
 *   空规则短路零装载，T-PERM-083/095；单条通知支线 filterPermMutex/computePermMutex
 *   已随 T-PERM-092 裁剪删除）。
 * 角色面纯计算（{@link #computeRoleMutex}）与通知解耦：
 * 共享内核主体解析消费纯计算，命中证据由引擎在执行结束时统一输出（T-ACCESS-173，
 * 原带通知包装 {@code filterRoleMutex}/{@code resolveJudgementRoleIds} 已清理）。
 * 角色互斥规则通过统一 CacheService 缓存提高查询性能。
 * </p>
 */
@Service
public class PermissionConflictDomainServiceImpl implements PermissionConflictDomainService {

    private static final Logger log = LoggerFactory.getLogger(PermissionConflictDomainServiceImpl.class);

    private final PermissionConflictRuleMapper conflictRuleMapper;
    private final CacheService cacheService;
    private final ObjectMapper objectMapper;
    private final SubjectDomainService subjectDomainService;

    /**
     * 构造函数注入依赖
     *
     * @param conflictRuleMapper        权限冲突规则数据访问层
     * @param cacheService              统一缓存服务，用于缓存角色互斥规则
     * @param objectMapper              JSON解析器
     * @param subjectDomainService      主体领域服务，用于按角色反查用户与有效角色解析（存量双持判定与运行时同源）
     */
    public PermissionConflictDomainServiceImpl(PermissionConflictRuleMapper conflictRuleMapper,
                                                CacheService cacheService,
                                                ObjectMapper objectMapper,
                                                SubjectDomainService subjectDomainService) {
        this.conflictRuleMapper = conflictRuleMapper;
        this.cacheService = cacheService;
        this.objectMapper = objectMapper;
        this.subjectDomainService = subjectDomainService;
    }

    /**
     * S/H-D 纯角色互斥计算（T-PERM-083，2026-09-25 拍板定案算法；不通知）。
     * <p>
     * H = 规则两端都在原始集 S 的全部命中对；D = H 端点并集；结果 = S − D——
     * 一次算全、一次删净：规则顺序无关（旧顺序遍历边删边判的顺序依赖终结，
     * registry 2026-09-22 留观②闭合）、仅持单端不成对不删（无图连通传递删除）。
     * 删多为预期收紧（灰度差异按设计 §10.5 预期修复登记，非回归）。
     * </p>
     */
    @Override
    public RoleMutexComputation computeRoleMutex(Long tenantId, Set<Long> effectiveRoleIds) {
        List<RoleMutexPair> mutexPairs = loadMutexPairs(tenantId);
        List<RolePairRef> hits = new ArrayList<>();
        Set<Long> dropped = new HashSet<>();
        for (RoleMutexPair pair : mutexPairs) {
            if (pair.first() != null && pair.second() != null
                && effectiveRoleIds.contains(pair.first()) && effectiveRoleIds.contains(pair.second())) {
                hits.add(new RolePairRef(pair.first(), pair.second()));
                dropped.add(pair.first());
                dropped.add(pair.second());
            }
        }
        // LinkedHashSet 而非 Set.copyOf：SetN 的迭代起点按 JVM 级随机盐旋转（跨重启顺序漂移），
        // 内核按角色迭代序拼接主体的授权清单与描述——保持跨运行确定序（claude 外评 P3-1）
        Set<Long> kept = new LinkedHashSet<>(effectiveRoleIds);
        kept.removeAll(dropped);
        return new RoleMutexComputation(Collections.unmodifiableSet(kept), hits);
    }

    /**
     * 角色互斥规则装载（ROLE_MUTEX_RULE 缓存 JSON 优先，miss/损坏回源 DB 并回填）。
     */
    private List<RoleMutexPair> loadMutexPairs(Long tenantId) {
        String cachedJson = cacheService.get(AccessCacheCatalog.ROLE_MUTEX_RULE, tenantId, "all");

        if (cachedJson != null) {
            try {
                List<Map<String, Long>> cachedRules = objectMapper.readValue(cachedJson,
                    new TypeReference<List<Map<String, Long>>>() {});
                return cachedRules.stream()
                    .map(m -> new RoleMutexPair(m.get("first"), m.get("second")))
                    .collect(Collectors.toList());
            } catch (Exception e) {
                log.warn("Failed to parse cached mutex rules, fallback to DB: tenantId={}", tenantId);
            }
        }
        return loadMutexRulesFromDb(tenantId);
    }

    /**
     * 授予前互斥冲突检测（T-PERM-063 写路径校验；T-PERM-075 区间交语义）。
     * <p>
     * 规则 DB 直查（不经缓存），新建规则即刻生效于授予校验。
     * 冲突判定：两个互斥角色各自任一持有窗口重叠（闭区间，null=无限端）才命中——
     * 真正不相交的未来窗口放行（U002-1 拍板）。
     * </p>
     */
    @Override
    public List<RoleMutexAssignConflict> findAssignMutexConflicts(
        Long tenantId, Map<Long, Set<SubjectDomainService.RawHolding>> holdingsByUser) {
        return findAssignMutexConflicts(tenantId, holdingsByUser, null);
    }

    /**
     * 授予前互斥冲突检测（T-PERM-063 写路径校验；T-PERM-075 区间交语义）。
     * <p>
     * 规则 DB 直查（不经缓存），新建规则即刻生效于授予校验；批级调用方
     * （full-sync）经预载重载复用循环前装载的规则集（claude 外评 P3-1）。
     * 冲突判定：两个互斥角色各自任一持有窗口重叠（闭区间，null=无限端，
     * 倒置窗口视为空窗）才命中——真正不相交的未来窗口放行（U002-1 拍板）。
     * </p>
     */
    @Override
    public List<RoleMutexAssignConflict> findAssignMutexConflicts(
        Long tenantId, Map<Long, Set<SubjectDomainService.RawHolding>> holdingsByUser,
        List<PermissionConflictRule> preloadedRules) {
        if (holdingsByUser == null || holdingsByUser.isEmpty()) {
            return List.of();
        }
        List<PermissionConflictRule> rules = preloadedRules != null
            ? preloadedRules
            : conflictRuleMapper.selectByConflictType(tenantId, ConflictType.ROLE_MUTEX.getValue());
        if (rules.isEmpty()) {
            return List.of();
        }
        List<RoleMutexAssignConflict> conflicts = new ArrayList<>();
        for (Map.Entry<Long, Set<SubjectDomainService.RawHolding>> entry : holdingsByUser.entrySet()) {
            Set<SubjectDomainService.RawHolding> holdings = entry.getValue();
            if (holdings == null || holdings.size() < 2) {
                continue;
            }
            for (PermissionConflictRule rule : rules) {
                if (rule.getFirstAbstractRoleId() != null && rule.getSecondAbstractRoleId() != null
                    && hasOverlappingWindows(holdings, rule.getFirstAbstractRoleId(), rule.getSecondAbstractRoleId())) {
                    conflicts.add(new RoleMutexAssignConflict(
                        entry.getKey(), rule.getId(),
                        rule.getFirstAbstractRoleId(), rule.getSecondAbstractRoleId()));
                }
            }
        }
        return conflicts;
    }

    @Override
    public List<PermissionConflictRule> loadRoleMutexRulesFresh(Long tenantId) {
        return conflictRuleMapper.selectByConflictType(tenantId, ConflictType.ROLE_MUTEX.getValue());
    }

    /**
     * 窗口区间交判定：角色 X 与 Y 各自任一持有窗口重叠即冲突。
     * <p>
     * 闭区间语义（对齐运行时 selectValidByUserIdsWithValidity 谓词系）：
     * a.to >= b.from && b.to >= a.from，null 端=无穷——首尾相接（a.to == b.from）当天同刻有效算重叠；
     * 两窗口真正不相交（[m,n] 与 [n+ε,k]）放行。
     * </p>
     */
    private boolean hasOverlappingWindows(Set<SubjectDomainService.RawHolding> holdings,
                                          Long firstRoleId, Long secondRoleId) {
        // 倒置窗口（valid_from > valid_to）在运行时谓词下恒假（永不生效、不触发双删），
        // 判定前剔除——写守卫与运行时对同一数据不得给出相反结论（claude 外评 P3-2）
        List<SubjectDomainService.RawHolding> firstWindows = new ArrayList<>();
        List<SubjectDomainService.RawHolding> secondWindows = new ArrayList<>();
        for (SubjectDomainService.RawHolding holding : holdings) {
            if (neverEffective(holding)) {
                continue;
            }
            if (firstRoleId.equals(holding.roleId())) {
                firstWindows.add(holding);
            } else if (secondRoleId.equals(holding.roleId())) {
                secondWindows.add(holding);
            }
        }
        for (SubjectDomainService.RawHolding a : firstWindows) {
            for (SubjectDomainService.RawHolding b : secondWindows) {
                boolean aEndsAfterBStarts = a.validTo() == null || b.validFrom() == null
                    || !a.validTo().isBefore(b.validFrom());
                boolean bEndsAfterAStarts = b.validTo() == null || a.validFrom() == null
                    || !b.validTo().isBefore(a.validFrom());
                if (aEndsAfterBStarts && bEndsAfterAStarts) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 倒置窗口（from > to）：运行时谓词恒假，等同空窗不参与重叠判定。 */
    private boolean neverEffective(SubjectDomainService.RawHolding holding) {
        return holding.validFrom() != null && holding.validTo() != null
            && holding.validFrom().isAfter(holding.validTo());
    }

    /**
     * 存量双持查询（T-PERM-063 规则写路径守卫；T-PERM-075 口径扩展）。
     * <p>
     * 候选超集按角色直接绑定反查用户，
     * 收敛到原始持有窗口做区间交判定（未过期含未来窗口、含禁用持有）——与全部
     * 用户-角色写守卫同口径（U002 写时堵死），消除「绑定时拒、立规时放」双通道不一致；
     * 窗口真正不相交的双持不计。
     * </p>
     */
    @Override
    public List<Long> findUsersHoldingBothRoles(Long tenantId, Long firstRoleId, Long secondRoleId) {
        Set<Long> candidates = subjectDomainService.findUserIdsByEffectiveRoles(
            tenantId, Set.of(firstRoleId, secondRoleId));
        if (candidates.isEmpty()) {
            return List.of();
        }
        // T-PERM-075：收敛到原始持有窗口（未过期含未来窗口、含禁用持有），
        // 按区间交判定双持——与用户-角色全部写守卫同口径，消除「绑定时拒、立规时放」的双通道不一致
        Map<Long, Set<SubjectDomainService.RawHolding>> rawHoldings =
            subjectDomainService.batchResolveRawHoldings(tenantId, candidates);
        List<Long> holders = new ArrayList<>();
        for (Long userId : candidates) {
            if (hasOverlappingWindows(rawHoldings.getOrDefault(userId, Set.of()), firstRoleId, secondRoleId)) {
                holders.add(userId);
            }
        }
        return holders;
    }

    /**
     * 从数据库加载角色互斥规则并缓存
     * <p>
     * T-ACCESS-008：DB 读取前记录读取起点，回填只写剩余 TTL。
     * </p>
     */
    private List<RoleMutexPair> loadMutexRulesFromDb(Long tenantId) {
        CacheReadToken<String> readToken = cacheService.beginRead(AccessCacheCatalog.ROLE_MUTEX_RULE);
        List<PermissionConflictRule> rules = conflictRuleMapper.selectByConflictType(
            tenantId, ConflictType.ROLE_MUTEX.getValue());
        List<RoleMutexPair> mutexPairs = rules.stream()
            .map(r -> new RoleMutexPair(r.getFirstAbstractRoleId(), r.getSecondAbstractRoleId()))
            .collect(Collectors.toList());

        // 回填缓存（JSON格式，剩余 TTL；T-PERM-075：空规则集也缓存——防穿透。
        // 互斥过滤统一进全部判定入口后，空规则租户的每次判定都会读本缓存，
        // 不缓存空集会使判定路径每次打 DB。T-ACCESS-175 起 ROLE_MUTEX 规则增删改经
        // @PermissionChange 事务提交后立即失效本缓存并广播网关；写守卫 DB 直查不受影响）
        try {
            List<Map<String, Long>> toCache = mutexPairs.stream()
                .map(p -> Map.of("first", p.first(), "second", p.second()))
                .collect(Collectors.toList());
            String json = objectMapper.writeValueAsString(toCache);
            cacheService.put(readToken, tenantId, "all", json);
        } catch (Exception e) {
            log.warn("Failed to serialize mutex rules for caching: tenantId={}", tenantId);
        }
        return mutexPairs;
    }

    @Override
    public BatchPermMutexEvaluator openBatchMutexEvaluator(Long tenantId) {
        return new BatchPermMutexEvaluatorImpl(tenantId);
    }

    @Override
    public void assertOperationsUnreferenced(Long tenantId, Set<Long> operationIds) {
        if (operationIds == null || operationIds.isEmpty()) {
            return;
        }
        List<PermissionConflictRule> referencing = new ArrayList<>();
        SqlBatches.forEach(List.copyOf(operationIds), batch -> referencing.addAll(
            conflictRuleMapper.selectPermMutexByOperationIds(tenantId, new LinkedHashSet<>(batch))));
        if (!referencing.isEmpty()) {
            throw new BizException(AccessErrorCode.OPERATION_REFERENCED.getCode(),
                AccessErrorCode.OPERATION_REFERENCED.getMessage()
                    + " (PERM_MUTEX rules=" + referencing.stream().map(PermissionConflictRule::getId).sorted().toList() + ")");
        }
    }

    /**
     * 请求级批量互斥评估器（T-PERM-061：静态数据共享装载 + 计算通知解耦）。
     * <p>
     * 规则惰性装载一次；剔除语义＝条目直接携带操作 ID，规则两端都在条目操作 ID 集合中时
     * 两端全部剔除（真实 triggeredRuleIds 由 AND 判定直返），不通知——互斥命中证据
     * 由新引擎按 ConflictEvidence 受控输出日志（T-PERM-088）。入口评估集合已由引擎按操作
     * 覆盖闭包选定，本评估器不展开覆盖关系（T-ACCESS-172 去位掩码后不再按位查表解析操作）。
     * </p>
     */
    private final class BatchPermMutexEvaluatorImpl implements BatchPermMutexEvaluator {

        private final Long tenantId;
        private List<PermissionConflictRule> rules;
        private Map<Long, PermissionConflictRule> ruleById = Map.of();

        BatchPermMutexEvaluatorImpl(Long tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public PermMutexComputation compute(List<RolePermEntry> entries) {
            if (entries == null || entries.isEmpty()) {
                return new PermMutexComputation(List.of(), Set.of());
            }
            ensureRulesLoaded();
            // I01（T-PERM-095）：空规则租户直接返回原条目——getDenied*
            // 切换本评估器通道（PQ-01 逐 item 修复）后不得多付一次数据库查询
            if (rules.isEmpty()) {
                return new PermMutexComputation(List.copyOf(entries), Set.of());
            }
            // 集合语义：对子集整体算 opIds，两端同场才冲突且两端全丢。
            // 作用域（T-ACCESS-175）：规则选了资源类型时只看该类型上的授权——两端操作须同时出现在该
            // 类型的条目里才命中，剔除也只落在该类型的条目上；未选类型（null）对全部类型生效
            Set<Long> opIds = new HashSet<>();
            Map<Integer, Set<Long>> opIdsByType = new HashMap<>();
            for (RolePermEntry entry : entries) {
                Long opId = entry.operationPermissionId();
                if (opId == null) {
                    continue;
                }
                opIds.add(opId);
                if (entry.resourceType() != null) {
                    opIdsByType.computeIfAbsent(entry.resourceType(), ignored -> new HashSet<>()).add(opId);
                }
            }
            Set<Long> triggeredRuleIds = new LinkedHashSet<>();
            // 键为规则的作用域类型，null=全局规则
            Map<Integer, Set<Long>> conflictingOpIdsByScope = new HashMap<>();
            for (PermissionConflictRule rule : rules) {
                Long firstOp = rule.getFirstOperationPermissionId();
                Long secondOp = rule.getSecondOperationPermissionId();
                if (firstOp == null || secondOp == null) {
                    continue;
                }
                Integer scope = rule.getResourceTypeValue();
                Set<Long> scopedOpIds = scope == null ? opIds : opIdsByType.getOrDefault(scope, Set.of());
                if (scopedOpIds.contains(firstOp) && scopedOpIds.contains(secondOp)) {
                    triggeredRuleIds.add(rule.getId());
                    Set<Long> conflicting = conflictingOpIdsByScope.computeIfAbsent(scope, ignored -> new HashSet<>());
                    conflicting.add(firstOp);
                    conflicting.add(secondOp);
                }
            }
            Set<Long> globalConflictingOpIds = conflictingOpIdsByScope.getOrDefault(null, Set.of());
            List<RolePermEntry> filtered = entries.stream()
                .filter(entry -> entry.operationPermissionId() == null
                    || !isConflicting(entry, globalConflictingOpIds, conflictingOpIdsByScope))
                .collect(Collectors.toList());
            return new PermMutexComputation(filtered, triggeredRuleIds);
        }

        /** 条目是否落在命中的互斥操作上：全局命中直接算；带作用域的命中只对同类型条目生效。 */
        private static boolean isConflicting(RolePermEntry entry, Set<Long> globalConflictingOpIds,
                                             Map<Integer, Set<Long>> conflictingOpIdsByScope) {
            Long opId = entry.operationPermissionId();
            if (globalConflictingOpIds.contains(opId)) {
                return true;
            }
            Set<Long> scoped = conflictingOpIdsByScope.get(entry.resourceType());
            return scoped != null && scoped.contains(opId);
        }

        @Override
        public List<MutexRuleRef> describeRules(Set<Long> ruleIds) {
            if (ruleIds == null || ruleIds.isEmpty() || rules == null) {
                return List.of();
            }
            // 端点缺失规则与 compute 的 AND 判定同守卫（外评 P3：MutexRuleRef 组件为 long，null 拆箱 NPE）
            return ruleIds.stream().sorted()
                .map(ruleById::get)
                .filter(Objects::nonNull)
                .filter(rule -> rule.getFirstOperationPermissionId() != null && rule.getSecondOperationPermissionId() != null)
                .map(rule -> new MutexRuleRef(rule.getId(),
                    rule.getFirstOperationPermissionId(), rule.getSecondOperationPermissionId()))
                .toList();
        }

        private void ensureRulesLoaded() {
            if (rules != null) {
                return;
            }
            rules = conflictRuleMapper.selectByConflictType(tenantId, ConflictType.PERM_MUTEX.getValue());
            Map<Long, PermissionConflictRule> index = new LinkedHashMap<>();
            for (PermissionConflictRule rule : rules) {
                index.put(rule.getId(), rule);
            }
            ruleById = Map.copyOf(index);
        }
    }


    /**
     * 角色互斥对内部记录类
     * <p>
     * 用于存储互斥的两个角色ID。
     * </p>
     */
    private record RoleMutexPair(Long first, Long second) {}
}
