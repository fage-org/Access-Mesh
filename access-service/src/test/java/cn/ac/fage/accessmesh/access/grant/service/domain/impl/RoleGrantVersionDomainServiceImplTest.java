package cn.ac.fage.accessmesh.access.grant.service.domain.impl;

import cn.ac.fage.accessmesh.access.grant.mapper.RoleGrantVersionMapper;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 角色授权版本领域服务（T-ACCESS-171，重构方案 §6.1）：无记录视为 0；条件递增只在版本相等时生效，
 * 不匹配抛 GRANT_VERSION_CONFLICT；批量递增按 SqlBatches 分批且批内按角色 id 升序。
 */
@ExtendWith(MockitoExtension.class)
class RoleGrantVersionDomainServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Long ROLE = 20L;

    @Mock private RoleGrantVersionMapper roleGrantVersionMapper;

    private RoleGrantVersionDomainServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RoleGrantVersionDomainServiceImpl(roleGrantVersionMapper);
    }

    @Test
    void absentRecordReadsAsVersionZero() {
        when(roleGrantVersionMapper.selectVersion(TENANT, ROLE)).thenReturn(null);

        assertThat(service.currentVersion(TENANT, ROLE)).isZero();
    }

    @Test
    void storedVersionIsReturnedAsIs() {
        when(roleGrantVersionMapper.selectVersion(TENANT, ROLE)).thenReturn(7L);

        assertThat(service.currentVersion(TENANT, ROLE)).isEqualTo(7L);
    }

    @Test
    void conditionalIncrementEnsuresRowExistsBeforeAdvancingMatchedVersion() {
        when(roleGrantVersionMapper.incrementWhereVersion(eq(TENANT), eq(ROLE), eq(4L), any())).thenReturn(1);

        service.incrementIfCurrent(TENANT, ROLE, 4L);

        // 首次 UPSERT 先于条件递增：无记录的角色以 0 起算，expected=0 的首次提交必须能成功
        InOrder order = inOrder(roleGrantVersionMapper);
        order.verify(roleGrantVersionMapper).insertInitial(eq(TENANT), eq(ROLE), any());
        order.verify(roleGrantVersionMapper).incrementWhereVersion(eq(TENANT), eq(ROLE), eq(4L), any());
    }

    @Test
    void staleExpectedVersionIsRejectedAsGrantVersionConflict() {
        when(roleGrantVersionMapper.incrementWhereVersion(eq(TENANT), eq(ROLE), eq(4L), any())).thenReturn(0);

        BizException error = assertThrows(BizException.class, () -> service.incrementIfCurrent(TENANT, ROLE, 4L));

        assertEquals(AccessErrorCode.GRANT_VERSION_CONFLICT.getCode(), error.getErrorCode());
    }

    @Test
    void emptyOrMissingRoleSetDoesNotTouchTheVersionTable() {
        service.incrementAll(TENANT, Set.of());
        service.incrementAll(TENANT, null);

        verifyNoInteractions(roleGrantVersionMapper);
    }

    @Test
    void batchIncrementIsSplitBySqlBatchesInRoleIdOrder() {
        List<Long> roleIds = new ArrayList<>();
        for (long id = 1200; id >= 1; id--) {
            roleIds.add(id);
        }

        service.incrementAll(TENANT, new java.util.LinkedHashSet<>(roleIds));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> captor = ArgumentCaptor.forClass(List.class);
        verify(roleGrantVersionMapper, times(3)).incrementBatch(eq(TENANT), captor.capture(), any());
        List<Long> flattened = captor.getAllValues().stream().flatMap(List::stream).toList();
        assertThat(captor.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeLessThanOrEqualTo(500));
        assertThat(flattened).hasSize(1200).isSorted().doesNotHaveDuplicates();
    }
}
