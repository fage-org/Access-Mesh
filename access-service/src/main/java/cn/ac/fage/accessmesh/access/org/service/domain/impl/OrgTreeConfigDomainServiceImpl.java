package cn.ac.fage.accessmesh.access.org.service.domain.impl;

import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgTreeConfigMapper;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 组织树配置领域服务实现类
 * <p>
 * 封装组织树配置的数据访问逻辑，提供默认配置查询、根解析等方法。
 * 组织树配置用于定义组织树的展示规则与归属边界。
 * 所有查询均带有租户隔离和删除标记过滤，确保数据安全。
 * </p>
 */
@Service
public class OrgTreeConfigDomainServiceImpl implements OrgTreeConfigDomainService {

    @Override
    public void guardNonOverlappingRoot(Long tenantId, Long rootOrgId, Long excludedConfigId) {
        if (rootOrgId == null || orgDomainService.selectValidById(tenantId, rootOrgId) == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                AccessErrorCode.ORG_NOT_FOUND.getMessage());
        }
        Set<Long> otherRoots = orgTreeConfigMapper.selectAllValid(tenantId).stream()
            .filter(config -> excludedConfigId == null || !excludedConfigId.equals(config.getId()))
            .map(SysOrgTreeConfig::getRootOrgId)
            .filter(java.util.Objects::nonNull)
            .collect(Collectors.toSet());
        if (otherRoots.isEmpty()) {
            return;
        }
        Set<Long> roots = new HashSet<>(otherRoots);
        roots.add(rootOrgId);
        Map<Long, List<Long>> ancestors = orgDomainService.batchGetAncestorIds(tenantId, roots);
        List<Long> candidateAncestors = ancestors.getOrDefault(rootOrgId, List.of());
        boolean overlaps = otherRoots.stream().anyMatch(other -> other.equals(rootOrgId)
            || candidateAncestors.contains(other)
            || ancestors.getOrDefault(other, List.of()).contains(rootOrgId));
        if (overlaps) {
            throw new BizException(AccessErrorCode.ORG_TREE_ROOT_OVERLAP.getCode(),
                AccessErrorCode.ORG_TREE_ROOT_OVERLAP.getMessage());
        }
    }

    private final SysOrgTreeConfigMapper orgTreeConfigMapper;
    private final OrgDomainService orgDomainService;
    private final UserOrgDomainService userOrgDomainService;

    /**
     * 构造函数注入依赖
     *
     * @param orgTreeConfigMapper 组织树配置数据访问层
     * @param orgDomainService    组织领域服务，用于祖先链解析
     * @param userOrgDomainService 用户-组织关系领域服务，用于身份目录归属守卫（T-ORG-002）
     */
    public OrgTreeConfigDomainServiceImpl(SysOrgTreeConfigMapper orgTreeConfigMapper,
                                          OrgDomainService orgDomainService,
                                          UserOrgDomainService userOrgDomainService) {
        this.orgTreeConfigMapper = orgTreeConfigMapper;
        this.orgDomainService = orgDomainService;
        this.userOrgDomainService = userOrgDomainService;
    }

    /**
     * 写入组织树配置（bootstrap 固定图专用；调用方负责装配完整字段与幂等检测）。
     */
    @Override
    public Long insert(SysOrgTreeConfig config) {
        orgTreeConfigMapper.insert(config);
        return config.getId();
    }

    /**
     * 查询租户的默认组织树配置
     */
    @Override
    public List<SysOrgTreeConfig> findDefaultConfigs(Long tenantId) {
        if (tenantId == null) {
            return List.of();
        }
        return orgTreeConfigMapper.selectDefaultConfigs(tenantId);
    }

    /**
     * 解析默认组织树的全部组织 ID（根 + 全部有效后代）。
     * 无默认配置的租户返回空列表——身份目录守卫按「无默认树语义」放行。
     */
    @Override
    public List<Long> resolveDefaultTreeOrgIds(Long tenantId) {
        List<SysOrgTreeConfig> defaultConfigs = findDefaultConfigs(tenantId);
        if (defaultConfigs.isEmpty()) {
            return List.of();
        }
        Long rootOrgId = defaultConfigs.get(0).getRootOrgId();
        if (rootOrgId == null) {
            return List.of();
        }
        return orgDomainService.getDescendantIdsIncludingSelf(tenantId, rootOrgId);
    }

    /**
     * 共享守卫核心（T-ORG-002 U001 拍板：拒绝并提示受影响人数）：
     * 默认树范围 old → new 收窄后失去最后归属的用户集合。
     * 两次批量查询：被移除范围（old - new）内组织的一次成员加载 +
     * 候选用户的一次全量归属加载，内存内过滤，无逐用户 SQL。
     */
    @Override
    public Set<Long> findUsersLosingDefaultHome(Long tenantId, Set<Long> oldDefaultOrgIds,
                                                Set<Long> newDefaultOrgIds) {
        if (tenantId == null || oldDefaultOrgIds == null || oldDefaultOrgIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> retainedOrgIds = newDefaultOrgIds == null ? Set.of() : newDefaultOrgIds;
        Set<Long> removedOrgIds = new HashSet<>(oldDefaultOrgIds);
        removedOrgIds.removeAll(retainedOrgIds);
        if (removedOrgIds.isEmpty()) {
            return Set.of();
        }
        List<SysUserOrg> removedMembers = userOrgDomainService.findByOrgIds(tenantId, List.copyOf(removedOrgIds));
        if (removedMembers == null || removedMembers.isEmpty()) {
            return Set.of();
        }
        Set<Long> candidateUserIds = removedMembers.stream()
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());
        // 候选用户全部归属一次加载，newDefaultOrgIds 内仍有归属者即保留
        Set<Long> retainedUserIds = userOrgDomainService.findByUserIds(tenantId, List.copyOf(candidateUserIds))
            .stream()
            .filter(uo -> retainedOrgIds.contains(uo.getOrgId()))
            .map(SysUserOrg::getUserId)
            .collect(Collectors.toSet());
        Set<Long> losingUserIds = new HashSet<>(candidateUserIds);
        losingUserIds.removeAll(retainedUserIds);
        return losingUserIds;
    }

    @Override
    public Set<Long> findUsersInRemovedRange(Long tenantId, Collection<Long> rootOrgIds, Set<Long> retainedOrgIds) {
        if (tenantId == null || rootOrgIds == null || rootOrgIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> removedOrgIds = new LinkedHashSet<>();
        orgDomainService.batchGetDescendantIds(tenantId, new LinkedHashSet<>(rootOrgIds))
            .values().forEach(removedOrgIds::addAll);
        if (retainedOrgIds != null) {
            removedOrgIds.removeAll(retainedOrgIds);
        }
        if (removedOrgIds.isEmpty()) {
            return Set.of();
        }
        Set<Long> userIds = new HashSet<>();
        SqlBatches.forEach(new ArrayList<>(removedOrgIds), batch ->
            userOrgDomainService.findByOrgIds(tenantId, batch)
                .forEach(relation -> userIds.add(relation.getUserId())));
        return userIds;
    }

    @Override
    public Set<Long> findUsersViolatingSingleAssoc(Long tenantId, Long treeConfigId) {
        if (tenantId == null || treeConfigId == null) {
            return Set.of();
        }
        return userOrgDomainService.findUsersWithMultipleNonPositionOrgsInTree(tenantId, treeConfigId);
    }

    @Override
    public String resolveTreeRootExternalId(Long tenantId, Long orgId) {
        if (tenantId == null || orgId == null) {
            throw new BizException(AccessErrorCode.ADMIN_INVALID_PARAM.getCode(),
                "tenantId/orgId required for tree root resolution");
        }
        // 1. 加载 org 自身（不存在则视为业务失败）
        SysOrg org = orgDomainService.selectValidById(tenantId, orgId);
        if (org == null) {
            throw new BizException(AccessErrorCode.ORG_NOT_FOUND.getCode(),
                AccessErrorCode.ORG_NOT_FOUND.getMessage());
        }
        // 2. 加载租户全部 SysOrgTreeConfig（不限 isDefault；user-org 关系适用于任何已配置树）
        List<SysOrgTreeConfig> configs = orgTreeConfigMapper.selectAllValid(tenantId);
        if (configs == null || configs.isEmpty()) {
            throw new BizException(AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED.getCode(),
                "ORG_TREE_ROOT_NOT_RESOLVED: no tree config for tenantId=" + tenantId
                    + ", orgId=" + orgId);
        }
        Set<Long> rootOrgIdSet = new HashSet<>();
        for (SysOrgTreeConfig cfg : configs) {
            if (cfg.getRootOrgId() != null) {
                rootOrgIdSet.add(cfg.getRootOrgId());
            }
        }
        // 3. orgId 自身命中 rootOrgId 集合
        if (rootOrgIdSet.contains(orgId)) {
            return String.valueOf(orgId);
        }
        // 4. 沿祖先链查找命中
        List<Long> ancestorIds = orgDomainService.getAncestorIds(tenantId, orgId);
        if (ancestorIds != null) {
            for (Long ancestorId : ancestorIds) {
                if (ancestorId != null && rootOrgIdSet.contains(ancestorId)) {
                    return String.valueOf(ancestorId);
                }
            }
        }
        // 5. 未命中：游离 org，禁止参与 user-org / user_role 同步，禁止 fallback "1"
        throw new BizException(AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED.getCode(),
            "ORG_TREE_ROOT_NOT_RESOLVED: orgId=" + orgId
                + " does not belong to any configured tree (tenantId=" + tenantId + ")");
    }

    @Override
    public Map<Long, String> resolveTreeRootExternalIds(Long tenantId, Collection<Long> orgIds) {
        if (tenantId == null) {
            throw new BizException(AccessErrorCode.ADMIN_INVALID_PARAM.getCode(),
                "tenantId required for batch tree root resolution");
        }
        Map<Long, SysOrgTreeConfig> resolved = findTreeConfigs(tenantId, orgIds);
        // org 不存在 / 游离 / 未配置树均视为 miss：禁止 fallback "1"，禁止部分返回
        assertAllResolved(tenantId, orgIds, resolved, "missing tree root for orgIds=");
        Map<Long, String> result = new LinkedHashMap<>();
        resolved.forEach((orgId, config) -> result.put(orgId, String.valueOf(config.getRootOrgId())));
        return result;
    }

    @Override
    public Map<Long, SysOrgTreeConfig> resolveTreeConfigs(Long tenantId, Collection<Long> orgIds) {
        Map<Long, SysOrgTreeConfig> resolved = findTreeConfigs(tenantId, orgIds);
        // 游离组织禁止参与 user-org 关系，禁止部分返回
        assertAllResolved(tenantId, orgIds, resolved, "missing tree config for orgIds=");
        return resolved;
    }

    @Override
    public SysOrgTreeConfig findDefaultTreeConfig(Long tenantId) {
        List<SysOrgTreeConfig> defaultConfigs = findDefaultConfigs(tenantId);
        if (defaultConfigs.isEmpty() || defaultConfigs.get(0).getRootOrgId() == null) {
            return null;
        }
        SysOrgTreeConfig defaultConfig = defaultConfigs.get(0);
        // 根组织失联（配置在而根已软删）视为无默认树语义，与展开默认树返回空同口径
        return orgDomainService.selectValidById(tenantId, defaultConfig.getRootOrgId()) == null
            ? null : defaultConfig;
    }

    @Override
    public SysOrgTreeConfig findDefaultTreeConfigOfOrg(Long tenantId, Long orgId) {
        SysOrgTreeConfig defaultConfig = orgId == null ? null : findDefaultTreeConfig(tenantId);
        if (defaultConfig == null) {
            return null;
        }
        SysOrgTreeConfig orgTree = findTreeConfigs(tenantId, List.of(orgId)).get(orgId);
        return orgTree != null && defaultConfig.getId().equals(orgTree.getId()) ? defaultConfig : null;
    }

    @Override
    public boolean isDefaultTreeOrg(Long tenantId, Long orgId) {
        return findDefaultTreeConfigOfOrg(tenantId, orgId) != null;
    }

    /** 未解析的 orgId（含 null 以外的缺失项）整批拒绝，message 含全部缺失项便于排障。 */
    private static void assertAllResolved(Long tenantId, Collection<Long> orgIds,
                                          Map<Long, SysOrgTreeConfig> resolved, String detail) {
        Set<Long> missing = new LinkedHashSet<>();
        for (Long orgId : orgIds == null ? Collections.<Long>emptySet() : orgIds) {
            if (orgId != null && !resolved.containsKey(orgId)) {
                missing.add(orgId);
            }
        }
        if (!missing.isEmpty()) {
            throw new BizException(AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED.getCode(),
                "ORG_TREE_ROOT_NOT_RESOLVED: " + detail + missing + " (tenantId=" + tenantId + ")");
        }
    }

    /**
     * 批量解析组织所属的树配置（orgId → 配置）；游离组织（不存在 / 不落在任何已配置树）不在结果中。
     * 一次加载租户全部树配置 + 一次批量祖先链，内存内按「自身或祖先命中配置根」匹配。
     */
    private Map<Long, SysOrgTreeConfig> findTreeConfigs(Long tenantId, Collection<Long> orgIds) {
        Set<Long> distinctOrgIds = new LinkedHashSet<>();
        for (Long id : orgIds == null ? Collections.<Long>emptySet() : orgIds) {
            if (id != null) {
                distinctOrgIds.add(id);
            }
        }
        if (distinctOrgIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Long, SysOrgTreeConfig> configByRootOrgId = new LinkedHashMap<>();
        List<SysOrgTreeConfig> configs = orgTreeConfigMapper.selectAllValid(tenantId);
        if (configs != null) {
            for (SysOrgTreeConfig cfg : configs) {
                if (cfg.getRootOrgId() != null) {
                    configByRootOrgId.putIfAbsent(cfg.getRootOrgId(), cfg);
                }
            }
        }
        Map<Long, SysOrgTreeConfig> result = new LinkedHashMap<>();
        if (configByRootOrgId.isEmpty()) {
            return result;
        }
        Map<Long, SysOrg> orgMap = orgDomainService.batchSelectValidByIdsMap(tenantId, distinctOrgIds);
        Map<Long, List<Long>> ancestorMap = orgDomainService.batchGetAncestorIds(tenantId, distinctOrgIds);
        for (Long orgId : distinctOrgIds) {
            // org 不存在视为未解析
            if (orgMap == null || !orgMap.containsKey(orgId)) {
                continue;
            }
            SysOrgTreeConfig hit = configByRootOrgId.get(orgId);
            if (hit == null) {
                List<Long> ancestors = ancestorMap == null ? null : ancestorMap.get(orgId);
                if (ancestors != null) {
                    for (Long ancestorId : ancestors) {
                        hit = ancestorId == null ? null : configByRootOrgId.get(ancestorId);
                        if (hit != null) {
                            break;
                        }
                    }
                }
            }
            if (hit != null) {
                result.put(orgId, hit);
            }
        }
        return result;
    }
}
