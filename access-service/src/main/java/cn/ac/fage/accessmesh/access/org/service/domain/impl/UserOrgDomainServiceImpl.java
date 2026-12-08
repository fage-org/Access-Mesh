package cn.ac.fage.accessmesh.access.org.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.constant.OrgOperationCodeMapper;
import cn.ac.fage.accessmesh.access.user.dto.resp.UserPageItemResp;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.org.mapper.SysUserOrgMapper;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 用户组织关联领域服务实现类
 * <p>
 * 封装用户与组织关联的数据访问逻辑，包括查询、删除、批量插入、主组织设置等。
 * 所有查询均带有租户隔离和删除标记过滤，确保数据安全。
 * 提供批量操作方法优化性能，避免N+1查询问题。
 * </p>
 */
@Service
public class UserOrgDomainServiceImpl implements UserOrgDomainService {

    private final SysUserOrgMapper userOrgMapper;
    private final OrgDomainService orgDomainService;

    /**
     * 构造函数注入依赖
     *
     * @param userOrgMapper   用户组织关联数据访问层
     * @param orgDomainService 组织领域服务，用于批量查询组织信息
     */
    public UserOrgDomainServiceImpl(SysUserOrgMapper userOrgMapper, OrgDomainService orgDomainService) {
        this.userOrgMapper = userOrgMapper;
        this.orgDomainService = orgDomainService;
    }

    /**
     * 查询用户的所有组织关联
     * <p>
     * 根据用户ID查询用户与组织的所有关联记录。
     * 带租户隔离和删除标记过滤。
     * </p>
     *
     * @param tenantId 租户ID，用于租户隔离
     * @param userId   用户ID
     * @return 用户组织关联列表
     */
    @Override
    public List<SysUserOrg> findByUserId(Long tenantId, Long userId) {
        if (userId == null) {
            return List.of();
        }
        return userOrgMapper.selectByUserIdAndTenant(tenantId, userId);
    }

    @Override
    public List<SysUserOrg> findByUserIds(Long tenantId, List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return userOrgMapper.selectByUserIdsAndTenant(tenantId, userIds);
    }

    @Override
    public List<SysUserOrg> findByOrgIds(Long tenantId, List<Long> orgIds) {
        if (orgIds == null || orgIds.isEmpty()) {
            return List.of();
        }
        return userOrgMapper.selectByOrgIdsAndTenant(tenantId, orgIds);
    }

    @Override
    public Set<Long> findUsersWithMultipleNonPositionOrgsInTree(Long tenantId, Long treeConfigId) {
        if (tenantId == null || treeConfigId == null) {
            return Set.of();
        }
        List<Long> userIds = userOrgMapper.selectUsersWithMultipleNonPositionOrgsInTree(tenantId, treeConfigId);
        return userIds == null || userIds.isEmpty() ? Set.of() : Set.copyOf(userIds);
    }

    /**
     * 删除用户与指定组织的关联
     * <p>
     * 用于移除单个用户组织关联。
     * 直接删除记录（非软删除）。
     * </p>
     *
     * @param tenantId 租户ID，用于租户隔离
     * @param userId   用户ID
     * @param orgId    组织ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByUserIdAndOrgId(Long tenantId, Long userId, Long orgId) {
        if (userId == null || orgId == null) {
            return;
        }
        userOrgMapper.deleteByUserIdAndOrgId(tenantId, userId, orgId);
    }

    /**
     * 批量删除多个用户的所有组织关联（单条 SQL）
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByUserIds(Long tenantId, java.util.Set<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        userOrgMapper.deleteByUserIds(tenantId, userIds);
    }

    /**
     * 批量删除多个用户与指定组织的关联（单条 SQL）
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteByUserIdsAndOrgId(Long tenantId, java.util.Set<Long> userIds, Long orgId) {
        if (userIds == null || userIds.isEmpty() || orgId == null) {
            return;
        }
        userOrgMapper.deleteByUserIdsAndOrgId(tenantId, userIds, orgId);
    }

    /**
     * 批量插入用户组织关联
     * <p>
     * 用于批量分配用户到组织场景，使用单条批量SQL优化性能。
     * </p>
     *
     * @param userOrgs 用户组织关联列表
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void insertBatch(List<SysUserOrg> userOrgs) {
        if (userOrgs == null || userOrgs.isEmpty()) {
            return;
        }
        userOrgMapper.insertBatch(userOrgs);
    }

    /**
     * 设置用户在指定组织树内的主组织
     * <p>
     * 先把同树旧主置为非主，再把目标关系置为主；其他组织树的 {@code is_primary} 不动。
     * 目标关系更新 0 行时抛 {@code USER_ORG_RELATION_NOT_FOUND}——否则只剩「清掉旧主、未置新主」，
     * 用户在该树的主归属静默丢失。
     * </p>
     *
     * @param tenantId     租户ID，用于租户隔离
     * @param userId       用户ID
     * @param orgId        组织ID
     * @param treeConfigId orgId 所属组织树配置ID
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setPrimaryOrgInTree(Long tenantId, Long userId, Long orgId, Long treeConfigId) {
        if (userId == null || orgId == null || treeConfigId == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        userOrgMapper.clearPrimaryByUserIdAndTreeConfigId(tenantId, userId, treeConfigId, now);
        int updated = userOrgMapper.updatePrimaryByUserIdAndOrgId(tenantId, userId, orgId, true, now);
        if (updated != 1) {
            throw new BizException(AccessErrorCode.USER_ORG_RELATION_NOT_FOUND.getCode(),
                AccessErrorCode.USER_ORG_RELATION_NOT_FOUND.getMessage());
        }
    }

    /**
     * 清除用户在指定组织树内的主标记
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void clearPrimaryInTree(Long tenantId, Long userId, Long treeConfigId) {
        if (userId == null || treeConfigId == null) {
            return;
        }
        userOrgMapper.clearPrimaryByUserIdAndTreeConfigId(
            tenantId, userId, treeConfigId, LocalDateTime.now());
    }

    /**
     * 获取用户关联的组织简要信息列表
     * <p>
     * 查询用户关联的所有组织，返回组织简要信息（ID、名称、类型、是否主组织）。
     * 批量查询组织信息避免N+1问题。
     * </p>
     *
     * @param tenantId 租户ID，用于租户隔离
     * @param userId   用户ID
     * @return 组织简要信息列表
     */
    @Override
    public List<UserPageItemResp.OrgBrief> getUserOrgBriefs(Long tenantId, Long userId) {
        List<SysUserOrg> userOrgs = findByUserId(tenantId, userId);
        if (userOrgs.isEmpty()) {
            return List.of();
        }

        // 批量查询组织信息（避免N+1问题）
        Set<Long> orgIds = userOrgs.stream().map(SysUserOrg::getOrgId).collect(Collectors.toSet());
        Map<Long, SysOrg> orgMap = orgDomainService.batchSelectValidByIdsMap(tenantId, orgIds);

        return userOrgs.stream().map(uo -> {
            SysOrg org = orgMap.get(uo.getOrgId());
            String orgName = org != null ? org.getName() : null;
            Integer orgType = org != null ? org.getOrgType() : null;
            return new UserPageItemResp.OrgBrief(uo.getOrgId(), orgName, orgType, Boolean.TRUE.equals(uo.getIsPrimary()));
        }).collect(Collectors.toList());
    }
}
