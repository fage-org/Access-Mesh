package cn.ac.fage.accessmesh.access.engine.core;

import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.access.projection.PermConstants;
import cn.ac.fage.accessmesh.access.role.entity.AbstractRole;
import cn.ac.fage.accessmesh.access.user.entity.AbstractUser;
import cn.ac.fage.accessmesh.access.role.entity.UserRole;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.type.enums.RoleType;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.user.mapper.AbstractUserMapper;
import cn.ac.fage.accessmesh.access.role.mapper.UserRoleMapper;
import cn.ac.fage.accessmesh.access.role.mapper.UserRoleQueryMapper;
import cn.ac.fage.accessmesh.access.role.dto.projection.UserRoleProjection;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.lock.LockBusyException;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.LockObserveSupport;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 主体领域服务实现类
 * <p>
 * 合并 AbstractUserDomainServiceImpl、AbstractRoleDomainServiceImpl、UserRoleDomainServiceImpl 三个旧实现。
 * 提供用户、角色、用户角色关系的基础数据访问和解析功能。
 * 用户角色解析经统一缓存（有效角色目录为 L2_ONLY Redis 缓存，授权读取不建本地 L1）。
 * GROUP_ROLE 运行时展开已退役（T-PERM-123）：user_role 中 target_type='GROUP_ROLE' 的存量绑定行被忽略，
 * 有效角色与原始持有候选只含直接持有。
 * </p>
 */
@Service
public class SubjectDomainServiceImpl implements SubjectDomainService {

    @Override
    public void lockUserWrites(Long tenantId) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("主体写守卫必须在事务中调用");
        }
        String lockKey = SUBJECT_LOCK_NAME + ":" + tenantId;
        Duration budget = lockObservation.remainingWaitBudget(lockKey, null);
        long waitMillis = budget != null ? budget.toMillis() : 0L;
        long started = lockObservation.start();
        String previousTimeout = null;
        boolean timeoutApplied = false;
        if (waitMillis > 0) {
            previousTimeout = abstractUserMapper.currentLockTimeout();
            abstractUserMapper.setLocalLockTimeout(waitMillis + "ms");
            timeoutApplied = true;
        }
        try {
            abstractUserMapper.lockUserWrites(tenantId);
        } catch (RuntimeException exception) {
            if (isPostgresLockTimeout(exception)) {
                throw new LockBusyException(lockKey, budget != null ? budget : Duration.ofMillis(waitMillis));
            }
            throw exception;
        }
        if (timeoutApplied && previousTimeout != null) {
            abstractUserMapper.setLocalLockTimeout(previousTimeout);
        }
        lockObservation.acquired(SUBJECT_LOCK_NAME, tenantId, started);
    }

    /** PostgreSQL lock_timeout 触发 SQLState 55P03（lock_not_available）。 */
    private static boolean isPostgresLockTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /** 耗时观测日志中的主体锁名（租户级事务锁，按 tenantId 字段区分）。 */
    private static final String SUBJECT_LOCK_NAME = "subject";


    @Override
    public AbstractRole findRoleByIdentity(Long tenantId, Integer roleType, String externalId) {
        return abstractRoleMapper.selectByTypeAndExternalId(tenantId, roleType, externalId);
    }

    @Override
    public List<UserRole> findRoleBindings(Long tenantId, Long roleId) {
        return userRoleMapper.selectValidByTargetIdAndType(tenantId, roleId, PermConstants.TargetType.ROLE);
    }

    private final AbstractUserMapper abstractUserMapper;
    private final AbstractRoleMapper abstractRoleMapper;
    private final UserRoleMapper userRoleMapper;
    private final UserRoleQueryMapper userRoleQueryMapper;
    private final CacheService cacheService;
    private final LockObserveSupport lockObservation;

    /**
     * 构造函数注入依赖
     *
     * @param abstractUserMapper  抽象用户数据访问层
     * @param abstractRoleMapper  抽象角色数据访问层
     * @param userRoleMapper      用户角色数据访问层
     * @param cacheService        统一缓存服务
     * @param lockObservation     主体锁等待/持锁耗时观测（T-ACCESS-166）
     */
    public SubjectDomainServiceImpl(AbstractUserMapper abstractUserMapper,
                                    AbstractRoleMapper abstractRoleMapper,
                                    UserRoleMapper userRoleMapper,
                                    UserRoleQueryMapper userRoleQueryMapper,
                                    CacheService cacheService,
                                    LockObserveSupport lockObservation) {
        this.abstractUserMapper = abstractUserMapper;
        this.abstractRoleMapper = abstractRoleMapper;
        this.userRoleMapper = userRoleMapper;
        this.userRoleQueryMapper = userRoleQueryMapper;
        this.cacheService = cacheService;
        this.lockObservation = lockObservation;
    }

    // ===== AbstractUser =====

    /**
     * 查询有效的用户实体
     *
     * @param tenantId 租户ID
     * @param userId   用户ID
     * @return 用户实体，不存在返回null
     */
    @Override
    public AbstractUser selectValidUserById(Long tenantId, Long userId) {
        if (userId == null) {
            return null;
        }
        return abstractUserMapper.selectValidById(userId, tenantId);
    }

    @Override
    public Set<Integer> findUserTypesWithValidRows(Long tenantId, Collection<Integer> userTypes) {
        if (userTypes == null || userTypes.isEmpty()) {
            return Collections.emptySet();
        }
        return new HashSet<>(abstractUserMapper.selectDistinctUserTypesWithValidRows(tenantId, userTypes));
    }

    // ===== AbstractRole =====

    /**
     * 创建角色
     * <p>
     * 创建新的角色实体。如果指定父角色，需确保父角色存在且类型匹配。
     * </p>
     *
     * @param tenantId   租户ID
     * @param parentId   父角色ID，可选
     * @param roleType   角色类型值
     * @param externalId 外部ID
     * @param name       角色名称
     * @param sortOrder  排序值，可选
     * @param extra      扩展JSON，可选
     * @return 新创建的角色ID
     * @throws BizException 父角色不存在或类型不匹配时抛出
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createRole(Long tenantId, Long parentId, Integer roleType,
                           String externalId, String name, Integer sortOrder, String extra) {
        RoleType rt = RoleType.fromValue(roleType);

        if (parentId != null) {
            AbstractRole parent = selectValidRoleById(tenantId, parentId);
            if (parent == null) {
                throw new BizException(AccessErrorCode.ROLE_NOT_FOUND.getCode(), "Parent role not found: " + parentId);
            }
            if (!parent.getRoleType().equals(roleType)) {
                throw new BizException(AccessErrorCode.ROLE_TYPE_MISMATCH.getCode(),
                    "Child roleType must match parent roleType: expected " + parent.getRoleType() + ", got " + roleType);
            }
        }

        AbstractRole role = new AbstractRole();
        role.setTenantId(tenantId);
        role.setParentId(parentId);
        role.setRoleType(roleType);
        role.setExternalId(externalId);
        role.setName(name);
        role.setStatus(1);
        role.setSortOrder(sortOrder != null ? sortOrder : 0);
        role.setExtra(extra);
        LocalDateTime now = LocalDateTime.now();
        role.setCreatedAt(now);
        role.setUpdatedAt(now);
        role.setDeleteFlag(0L);
        abstractRoleMapper.insert(role);
        return role.getId();
    }

    @Override
    public AbstractRole selectValidRoleById(Long tenantId, Long roleId) {
        if (roleId == null) {
            return null;
        }
        // T-ACCESS-019 IT 暴露的存量参数反转：mapper 约定为 (id, tenantId)，
        // 原实参 (tenantId, roleId) 使 updateRole/moveRole/deleteRoles 对 roleId≠租户号的角色恒报不存在
        return abstractRoleMapper.selectValidById(roleId, tenantId);
    }

    @Override
    public Set<Integer> findRoleTypesWithValidRows(Long tenantId, Collection<Integer> roleTypes) {
        if (roleTypes == null || roleTypes.isEmpty()) {
            return Collections.emptySet();
        }
        return new HashSet<>(abstractRoleMapper.selectDistinctRoleTypesWithValidRows(tenantId, roleTypes));
    }

    @Override
    public List<AbstractRole> selectValidRolesByIds(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return Collections.emptyList();
        }
        return abstractRoleMapper.selectValidByIds(tenantId, roleIds);
    }

    // ===== user_role 原始行层（Q-009，T-ACCESS-046）：无缓存直读直写，一致性档位见接口 javadoc =====

    @Override
    public List<UserRole> selectValidUserRolesByUserIds(Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyList();
        }
        return userRoleMapper.selectValidByUserIds(tenantId, userIds);
    }

    @Override
    public List<UserRole> selectValidUserRolesByUserIdsAndTargetIds(Long tenantId, Set<Long> userIds,
                                                                     Set<Long> targetIds, String targetType) {
        if (userIds == null || userIds.isEmpty() || targetIds == null || targetIds.isEmpty()) {
            return Collections.emptyList();
        }
        return userRoleMapper.selectValidByUserIdsAndTargetIds(tenantId, userIds, targetIds, targetType);
    }

    @Override
    public List<UserRole> selectValidUserRolesByUserIdsAndTargetId(Long tenantId, Set<Long> userIds,
                                                                    Long targetId, String targetType) {
        if (userIds == null || userIds.isEmpty() || targetId == null) {
            return Collections.emptyList();
        }
        return userRoleMapper.selectValidByUserIdsAndTargetId(tenantId, userIds, targetId, targetType);
    }

    @Override
    public List<UserRole> selectValidUserRolesByUserIdsTypeAndTargetIds(Long tenantId, Set<Long> userIds,
                                                                         String targetType, Set<Long> targetIds) {
        if (userIds == null || userIds.isEmpty() || targetIds == null || targetIds.isEmpty()) {
            return Collections.emptyList();
        }
        return userRoleMapper.selectValidByUserIdsTypeAndTargetIds(tenantId, userIds, targetType, targetIds);
    }

    @Override
    public List<UserRole> selectValidUserRolesByUserIdWithValidity(Long tenantId, Long userId,
                                                                    LocalDateTime now) {
        if (userId == null) {
            return Collections.emptyList();
        }
        // mapper 既有签名为 (userId, tenantId)——服务面归一 tenantId 领先后在此转序
        return userRoleMapper.selectValidByUserIdWithValidity(userId, tenantId, now);
    }

    @Override
    public List<UserRoleProjection> selectUserRoleProjections(Long tenantId, Long abstractUserId,
                                                              LocalDateTime now) {
        if (abstractUserId == null) {
            return Collections.emptyList();
        }
        return userRoleQueryMapper.selectUserRoleProjections(tenantId, abstractUserId, now);
    }

    @Override
    public void insertUserRoles(List<UserRole> userRoles) {
        if (userRoles == null || userRoles.isEmpty()) {
            return;
        }
        userRoleMapper.insertBatch(userRoles);
    }

    @Override
    public void updateUserRoleWindows(Long tenantId, List<UserRole> userRoles, Long operatorId,
                                      LocalDateTime updatedAt) {
        if (userRoles.isEmpty()) {
            return;
        }
        int updated = userRoleMapper.batchUpdateWindows(tenantId, userRoles, operatorId, updatedAt);
        if (updated != userRoles.size()) {
            // 装载与更新之间行被并发软删/改 owner/改 relation——并发冲突而非参数问题，
            // 对齐 20058 先例报「请重试」语义（T-ADMIN-030 外评处置）
            throw new BizException(AccessErrorCode.USER_ROLE_CONCURRENT_CONFLICT.getCode(),
                "User-role bindings changed concurrently; reload and retry");
        }
    }

    @Override
    public void softDeleteUserRolesBatch(Long tenantId, List<Long> ids, LocalDateTime deletedAt) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        userRoleMapper.softDeleteBatch(tenantId, ids, deletedAt);
    }

    @Override
    public void softDeleteUserRolesByAbstractUserIds(Long tenantId, Set<Long> userIds,
                                                      LocalDateTime deletedAt) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        userRoleMapper.softDeleteByAbstractUserIds(tenantId, userIds, deletedAt);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void softDeleteRoleBatch(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        abstractRoleMapper.softDeleteBatch(tenantId, new ArrayList<>(roleIds), now);
    }

    @Override
    public List<Long> resolveDescendantRoleIdsBatch(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> descendantIds = abstractRoleMapper.selectDescendantIdsBatch(tenantId, roleIds);
        return descendantIds != null ? descendantIds : Collections.emptyList();
    }

    // ===== UserRole =====

    /**
     * 解析用户的有效角色
     * <p>
     * 直接委托给批量方法，缓存检查统一在批量方法中处理。
     * </p>
     */
    @Override
    public Set<Long> resolveEffectiveRoles(Long tenantId, Long userId) {
        Map<Long, Set<Long>> batchResult = resolveEffectiveRolesBatch(tenantId, Set.of(userId));
        return batchResult.getOrDefault(userId, Collections.emptySet());
    }

    /**
     * 解析用户的原始持有候选（单用户便捷版，委托批量实现；语义见接口 javadoc）。
     */
    @Override
    public Set<SubjectDomainService.RawHolding> resolveRawHoldings(Long tenantId, Long userId) {
        Map<Long, Set<SubjectDomainService.RawHolding>> batchResult =
            batchResolveRawHoldings(tenantId, Set.of(userId));
        return batchResult.getOrDefault(userId, Collections.emptySet());
    }

    /**
     * 批量解析多个用户的有效角色
     * <p>
     * 使用批量查询方法避免N+1问题。
     * </p>
     */
    @Override
    public Map<Long, Set<Long>> batchResolveEffectiveRoles(Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        return resolveEffectiveRolesBatch(tenantId, userIds);
    }

    /**
     * 批量解析多个用户的有效角色（内部实现）
     * <p>
     * 实现真正的批量查询逻辑：
     * 1. 先通过 CacheService 检查 L2 缓存
     * 2. 批量查询未命中用户的UserRole记录
     * 3. 按用户分组直接持有的角色（存量 GROUP_ROLE 绑定行跳过）
     * 4. 批量过滤角色状态
     * 5. 写入缓存并返回结果
     * </p>
     */
    private Map<Long, Set<Long>> resolveEffectiveRolesBatch(Long tenantId, Set<Long> userIds) {
        Map<Long, Set<Long>> result = new HashMap<>(
            cacheService.getBatch(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userIds));
        Set<Long> uncachedUserIds = new HashSet<>(userIds);
        uncachedUserIds.removeAll(result.keySet());

        if (uncachedUserIds.isEmpty()) {
            return result;
        }

        // T-ACCESS-008：授权 L2 miss——数据库读取前记录单调时钟起点，回填只写剩余 TTL
        CacheReadToken<Set<Long>> readToken = cacheService.beginRead(AccessCacheCatalog.EFFECTIVE_ROLES);

        // T-ACCESS-019：DDL 语义 enabled=false 时鉴权不通过——禁用主体有效角色置空
        // （空集同样回填缓存，重新启用由写路径 markUsers 失效）
        Map<Long, Set<Long>> disabledEmpty = new HashMap<>();
        Set<Long> disabledUserIds = new HashSet<>(
            abstractUserMapper.selectDisabledIdsByIds(tenantId, uncachedUserIds));
        for (Long disabledId : disabledUserIds) {
            disabledEmpty.put(disabledId, Collections.emptySet());
            result.put(disabledId, Collections.emptySet());
        }
        uncachedUserIds.removeAll(disabledUserIds);
        if (uncachedUserIds.isEmpty()) {
            cacheService.putBatch(readToken, tenantId, disabledEmpty);
            return result;
        }

        // 2. 批量查询所有未命中缓存的用户的UserRole记录
        LocalDateTime now = LocalDateTime.now();
        List<UserRole> allUserRoles = userRoleMapper.selectValidByUserIdsWithValidity(tenantId, uncachedUserIds, now);

        // 3. 按userId分组直接持有的角色。T-PERM-123：GROUP_ROLE 运行时展开已退役，
        //    存量 target_type='GROUP_ROLE' 绑定行被忽略，不产生任何持有
        Map<Long, Set<Long>> userToRoleIds = new HashMap<>();
        Set<Long> allCandidateRoleIds = new HashSet<>();
        for (UserRole ur : allUserRoles) {
            if (PermConstants.TargetType.GROUP_ROLE.equals(ur.getTargetType())) {
                continue;
            }
            userToRoleIds.computeIfAbsent(ur.getAbstractUserId(), k -> new HashSet<>())
                .add(ur.getTargetId());
            allCandidateRoleIds.add(ur.getTargetId());
        }

        // 4. 批量查询所有AbstractRole并过滤状态
        Set<Long> enabledRoleIds = new HashSet<>();
        if (!allCandidateRoleIds.isEmpty()) {
            List<Long> enabledIdList = abstractRoleMapper.selectEnabledIdsByIds(tenantId, allCandidateRoleIds);
            enabledRoleIds = new HashSet<>(enabledIdList);
        }

        // 5. 在内存中为每个userId组装有效角色列表，并批量回填缓存（含禁用主体空集）
        Map<Long, Set<Long>> uncachedResults = new HashMap<>(disabledEmpty);
        for (Long userId : uncachedUserIds) {
            Set<Long> userRoleIds = userToRoleIds.getOrDefault(userId, Collections.emptySet());
            Set<Long> effectiveRoles = new HashSet<>(userRoleIds);
            effectiveRoles.retainAll(enabledRoleIds);

            uncachedResults.put(userId, effectiveRoles);
            result.put(userId, effectiveRoles);
        }

        cacheService.putBatch(readToken, tenantId, uncachedResults);

        return result;
    }

    /**
     * 批量解析多个用户的原始持有候选（T-PERM-075 写守卫专用，语义见接口 javadoc）。
     * <p>
     * 保留有效期窗口供互斥「区间交」判定——两个互斥角色的持有窗口真正不相交时放行。
     * 与 {@link #resolveEffectiveRolesBatch} 共享数据装载形态（未过期谓词差一个 valid_from 条件）
     * 但刻意不走缓存、不做启用/禁用/互斥过滤——写时守卫看原始候选，DB 新鲜读。
     * </p>
     */
    @Override
    public Map<Long, Set<SubjectDomainService.RawHolding>> batchResolveRawHoldings(Long tenantId, Set<Long> userIds) {
        Map<Long, List<SubjectDomainService.RawHolding>> multiset = buildRawHoldingsMultiset(tenantId, userIds);
        Map<Long, Set<SubjectDomainService.RawHolding>> result = new HashMap<>();
        for (Map.Entry<Long, List<SubjectDomainService.RawHolding>> entry : multiset.entrySet()) {
            result.put(entry.getKey(), new LinkedHashSet<>(entry.getValue()));
        }
        return result;
    }

    /**
     * 多重集形态（外评 R2，2026-09-22）：同值窗口按提供方各保留一份，供 full-sync
     * 批内工作状态按绑定粒度移除旧窗口；语义与集合版一致，见接口 javadoc。
     */
    @Override
    public Map<Long, List<SubjectDomainService.RawHolding>> batchResolveRawHoldingsMultiset(
            Long tenantId, Set<Long> userIds) {
        return buildRawHoldingsMultiset(tenantId, userIds);
    }

    /**
     * 原始持有候选装载核心（Set 版与多重集版共用，T-PERM-075 写守卫专用）。
     * <p>
     * 保留有效期窗口供互斥「区间交」判定——两个互斥角色的持有窗口真正不相交时放行。
     * 与 {@link #resolveEffectiveRolesBatch} 共享数据装载形态（未过期谓词差一个 valid_from 条件）
     * 但刻意不走缓存、不做启用/禁用/互斥过滤——写时守卫看原始候选，DB 新鲜读。
     * 直接持有保留行窗口（每绑定一份，多重集不折叠同值窗口）；存量组绑定行被忽略
     * （T-PERM-123：GROUP_ROLE 运行时展开已退役）。
     * </p>
     */
    private Map<Long, List<SubjectDomainService.RawHolding>> buildRawHoldingsMultiset(
            Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Collections.emptyMap();
        }
        LocalDateTime now = LocalDateTime.now();
        List<UserRole> allUserRoles = userRoleMapper.selectValidByUserIdsUnexpired(tenantId, userIds, now);

        // 直接持有保留行窗口。T-PERM-123：存量 target_type='GROUP_ROLE' 绑定行被忽略
        //（运行时展开已退役），原始持有候选只含直接持有行
        Map<Long, List<SubjectDomainService.RawHolding>> userToHoldings = new HashMap<>();
        for (UserRole ur : allUserRoles) {
            if (PermConstants.TargetType.GROUP_ROLE.equals(ur.getTargetType())) {
                continue;
            }
            userToHoldings.computeIfAbsent(ur.getAbstractUserId(), k -> new ArrayList<>())
                .add(new SubjectDomainService.RawHolding(
                    ur.getTargetId(), ur.getValidFrom(), ur.getValidTo()));
        }

        Map<Long, List<SubjectDomainService.RawHolding>> result = new HashMap<>();
        for (Long userId : userIds) {
            result.put(userId, userToHoldings.getOrDefault(userId, Collections.emptyList()));
        }
        return result;
    }

    /**
     * 批量失效多个用户的角色缓存
     */
    @Override
    public void invalidateRoleCacheBatch(Long tenantId, Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        cacheService.evictBatch(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userIds);
    }

    /**
     * 批量失效多个角色关联的所有用户缓存（T-PERM-018 P2：消除按角色循环 N+1）。
     * <p>
     * 一次查询多角色的直接持有用户（存量组绑定行不参与反查，T-PERM-123），
     * 一次 evictBatch(EFFECTIVE_ROLES)。
     * </p>
     */
    @Override
    public void invalidateRoleCacheByRoles(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        Set<Long> userIds = findUserIdsByEffectiveRoles(tenantId, roleIds);
        if (userIds.isEmpty()) {
            return;
        }
        cacheService.evictBatch(AccessCacheCatalog.EFFECTIVE_ROLES, tenantId, userIds);
    }

    @Override
    public Set<Long> findUserIdsByEffectiveRoles(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return Collections.emptySet();
        }

        return new HashSet<>(userRoleMapper.selectValidByTargetIdsAndType(
                tenantId, roleIds, PermConstants.TargetType.ROLE)
            .stream().map(UserRole::getAbstractUserId).filter(Objects::nonNull).collect(Collectors.toSet()));
    }
}
