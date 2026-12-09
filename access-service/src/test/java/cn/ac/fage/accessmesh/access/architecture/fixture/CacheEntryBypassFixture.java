package cn.ac.fage.accessmesh.access.architecture.fixture;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.common.cache.CacheService;

import java.util.List;
import java.util.Set;

/**
 * 架构断言负向自证夹具（T-ACCESS-173）：故意在共享内核（{@code engine.kernel}）之外调用
 * 查询侧缓存消费入口 {@code SubjectDomainService.resolveEffectiveRoles} 与直接读取
 * {@code AccessCacheCatalog.ROLE_PERM_SNAPSHOT}。
 * 仅被 {@code QueryBoundaryArchitectureTest} 以专用 ClassFileImporter 导入自证规则有牙——
 * 主断言的 DO_NOT_INCLUDE_TESTS 不含测试源集，本类永不进入主扫描面；禁止在任何测试/生产逻辑中实际调用。
 */
public class CacheEntryBypassFixture {

    private final SubjectDomainService subjects;
    private final CacheService cache;

    public CacheEntryBypassFixture(SubjectDomainService subjects, CacheService cache) {
        this.subjects = subjects;
        this.cache = cache;
    }

    /** 违规读取点（永不执行）：内核之外直调缓存消费入口即断言面违规。 */
    public Set<Long> violationPoint(Long tenantId, Long userId) {
        return subjects.resolveEffectiveRoles(tenantId, userId);
    }

    /** 违规读取点（永不执行）：内核之外直接消费 ROLE_PERM_SNAPSHOT 即断言面违规。 */
    public List<RolePermEntry> roleSnapshotViolationPoint(Long tenantId, Long roleId) {
        return cache.get(AccessCacheCatalog.ROLE_PERM_SNAPSHOT, tenantId, roleId);
    }
}
