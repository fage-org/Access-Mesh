package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.mapper.RoleGrantVersionMapper;
import cn.ac.fage.accessmesh.access.grant.service.domain.RoleGrantVersionDomainService;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 角色授权版本领域服务实现（T-ACCESS-171）：仅依赖本包 mapper，无缓存直写，不声明事务
 * （REQUIRED 跟随调用方，递增与授权行写入同事务）。
 */
@Service
public class RoleGrantVersionDomainServiceImpl implements RoleGrantVersionDomainService {

    private static final Logger log = LoggerFactory.getLogger(RoleGrantVersionDomainServiceImpl.class);

    private final RoleGrantVersionMapper roleGrantVersionMapper;

    public RoleGrantVersionDomainServiceImpl(RoleGrantVersionMapper roleGrantVersionMapper) {
        this.roleGrantVersionMapper = roleGrantVersionMapper;
    }

    @Override
    public long currentVersion(Long tenantId, Long roleId) {
        Long version = roleGrantVersionMapper.selectVersion(tenantId, roleId);
        return version == null ? 0L : version;
    }

    @Override
    public void incrementIfCurrent(Long tenantId, Long roleId, long expectedVersion) {
        LocalDateTime now = LocalDateTime.now();
        // 首次 UPSERT：无记录的角色以 0 起算，期望版本 0 的首次提交才能命中条件递增
        roleGrantVersionMapper.insertInitial(tenantId, roleId, now);
        if (roleGrantVersionMapper.incrementWhereVersion(tenantId, roleId, expectedVersion, now) != 1) {
            log.info("grant version conflict: tenantId={} roleId={} expectedVersion={} currentVersion={}",
                tenantId, roleId, expectedVersion, roleGrantVersionMapper.selectVersion(tenantId, roleId));
            throw new BizException(AccessErrorCode.GRANT_VERSION_CONFLICT.getCode(),
                AccessErrorCode.GRANT_VERSION_CONFLICT.getMessage());
        }
    }

    @Override
    public void incrementAll(Long tenantId, Set<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        // 按角色 id 升序写入：多行 UPSERT 的行锁顺序固定
        List<Long> orderedRoleIds = roleIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (orderedRoleIds.isEmpty()) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        SqlBatches.forEach(orderedRoleIds, batch -> roleGrantVersionMapper.incrementBatch(tenantId, batch, now));
    }
}
