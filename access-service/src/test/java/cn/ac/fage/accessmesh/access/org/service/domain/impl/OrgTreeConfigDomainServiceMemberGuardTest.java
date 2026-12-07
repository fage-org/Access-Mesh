package cn.ac.fage.accessmesh.access.org.service.domain.impl;

import cn.ac.fage.accessmesh.access.infrastructure.util.SqlBatches;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgTreeConfigMapper;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link OrgTreeConfigDomainServiceImpl#findUsersInRemovedRange}：组织树成员归属快照守卫核心（T-ACCESS-170）。
 * 被移出范围（树范围 − 保留范围）上持有成员关系的用户；只查被移出范围，成员按单批上限分批加载。
 */
@ExtendWith(MockitoExtension.class)
class OrgTreeConfigDomainServiceMemberGuardTest {

    private static final Long TENANT = 1L;

    @Mock private SysOrgTreeConfigMapper orgTreeConfigMapper;
    @Mock private OrgDomainService orgDomainService;
    @Mock private UserOrgDomainService userOrgDomainService;

    @InjectMocks
    private OrgTreeConfigDomainServiceImpl service;

    private SysUserOrg relation(long userId, long orgId) {
        SysUserOrg relation = new SysUserOrg();
        relation.setUserId(userId);
        relation.setOrgId(orgId);
        return relation;
    }

    @Test
    @DisplayName("保留范围覆盖整棵树（安全扩围）→ 空集，不查成员")
    void nothingLeavesSkipsMemberQuery() {
        when(orgDomainService.batchGetDescendantIds(TENANT, Set.of(11L))).thenReturn(Map.of(11L, List.of(11L)));

        assertThat(service.findUsersInRemovedRange(TENANT, List.of(11L), Set.of(10L, 11L))).isEmpty();

        verifyNoInteractions(userOrgDomainService);
    }

    @Test
    @DisplayName("只查被移出范围（树范围 − 保留范围）上的成员，返回去重用户")
    void queriesOnlyRemovedOrgsAndDeduplicatesUsers() {
        when(orgDomainService.batchGetDescendantIds(TENANT, Set.of(10L)))
            .thenReturn(Map.of(10L, List.of(10L, 11L, 12L)));
        when(userOrgDomainService.findByOrgIds(TENANT, List.of(11L, 12L)))
            .thenReturn(List.of(relation(100L, 11L), relation(100L, 12L), relation(101L, 12L)));

        assertThat(service.findUsersInRemovedRange(TENANT, List.of(10L), Set.of(10L)))
            .containsExactlyInAnyOrder(100L, 101L);
    }

    @Test
    @DisplayName("保留范围为 null 按空集处理（删除树配置：整棵树移出）")
    void nullRetainedTreatedAsEmpty() {
        when(orgDomainService.batchGetDescendantIds(TENANT, Set.of(10L))).thenReturn(Map.of(10L, List.of(10L)));
        when(userOrgDomainService.findByOrgIds(TENANT, List.of(10L))).thenReturn(List.of(relation(100L, 10L)));

        assertThat(service.findUsersInRemovedRange(TENANT, List.of(10L), null)).containsExactly(100L);
    }

    @Test
    @DisplayName("被移出范围超过单批上限 → 分批加载成员")
    void loadsMembersInBatches() {
        List<Long> treeRange = LongStream.rangeClosed(1, SqlBatches.BATCH_SIZE + 1).boxed().toList();
        when(orgDomainService.batchGetDescendantIds(TENANT, Set.of(1L))).thenReturn(Map.of(1L, treeRange));
        List<Integer> batchSizes = new ArrayList<>();
        when(userOrgDomainService.findByOrgIds(eq(TENANT), any())).thenAnswer(invocation -> {
            List<Long> batch = invocation.getArgument(1);
            batchSizes.add(batch.size());
            return List.of();
        });

        assertThat(service.findUsersInRemovedRange(TENANT, List.of(1L), Set.of())).isEmpty();

        assertThat(batchSizes).containsExactly(SqlBatches.BATCH_SIZE, 1);
    }

    @Test
    @DisplayName("无树根或租户为空 → 空集，不访问数据库")
    void emptyInputsReturnEmptyWithoutQueries() {
        assertThat(service.findUsersInRemovedRange(TENANT, List.of(), Set.of())).isEmpty();
        assertThat(service.findUsersInRemovedRange(null, List.of(10L), Set.of())).isEmpty();

        verifyNoInteractions(orgDomainService, userOrgDomainService);
    }
}
