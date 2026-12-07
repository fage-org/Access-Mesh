package cn.ac.fage.accessmesh.access.org.service;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.engine.constant.OrgOperationCodeMapper;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.TreeWriteLockSupport;
import cn.ac.fage.accessmesh.access.org.dto.req.UserOrgAssignReq;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.entity.SysOrgTreeConfig;
import cn.ac.fage.accessmesh.access.org.entity.SysUserOrg;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.UserOrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.impl.UserOrgWriteAppServiceImpl;
import cn.ac.fage.accessmesh.access.projection.LocalProjectionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link UserOrgWriteAppServiceImpl} 单测：
 * <ul>
 *   <li>removeUserFromOrg 默认树最后归属保护回归锁（T-ORG-002）：判定换绑共享守卫后行为不变——
 *       默认树内失去最后归属拒绝 11013、有其他归属放行、非默认树走 ORG 门禁分支不做归属判定</li>
 *   <li>assignUserToOrgs 按树维度（T-ACCESS-170）：关系行落 {@code tree_config_id}、single_assoc
 *       按「树内已有组织归属 + 本次新增」限制（岗位不计）、主组织仅默认树生效且先清同树旧主</li>
 * </ul>
 */
@ExtendWith(MockitoExtension.class)
class UserOrgWriteAppServiceTest {

    private static final Long TENANT = 1L;
    private static final Long OPERATOR = 9L;
    private static final Long USER_ID = 100L;
    private static final Long ORG_ID = 10L;

    private static final long TREE_DEFAULT = 900L;
    private static final long TREE_OTHER = 901L;
    private static final long ORG_A = 10L;
    private static final long ORG_B = 20L;
    private static final long ORG_X = 30L;

    @Mock private UserOrgDomainService userOrgDomainService;
    @Mock private OrgTreeConfigDomainService orgTreeConfigDomainService;
    @Mock private OrgDomainService orgDomainService;
    @Mock private AdminPermissionValidator permissionValidator;
    @Mock private LocalProjectionDomainService localProjectionDomainService;
    @Mock private TreeWriteLockSupport treeWriteLockSupport;

    private UserOrgWriteAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new UserOrgWriteAppServiceImpl(userOrgDomainService, orgTreeConfigDomainService,
            orgDomainService, permissionValidator, localProjectionDomainService,
            treeWriteLockSupport);
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, OPERATOR));
    }

    @AfterEach
    void tearDown() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    private SysOrg org(Long id, Integer orgType) {
        SysOrg org = new SysOrg();
        org.setId(id);
        org.setTenantId(TENANT);
        org.setOrgType(orgType);
        org.setCode("DEV");
        org.setParentId(1L);
        return org;
    }

    private static SysOrgTreeConfig treeConfig(long id, boolean singleAssoc) {
        SysOrgTreeConfig config = new SysOrgTreeConfig();
        config.setId(id);
        config.setTenantId(TENANT);
        config.setSingleAssoc(singleAssoc);
        return config;
    }

    private static SysUserOrg relation(long orgId, long treeConfigId) {
        SysUserOrg relation = new SysUserOrg();
        relation.setTenantId(TENANT);
        relation.setUserId(USER_ID);
        relation.setOrgId(orgId);
        relation.setTreeConfigId(treeConfigId);
        relation.setIsPrimary(false);
        return relation;
    }

    // ==================== removeUserFromOrg ====================

    @Test
    @DisplayName("默认树内移除且用户将失去最后归属 → 拒绝（USER_LOSE_DEFAULT_TREE_HOME 原 message）")
    void removeLastDefaultHomeRejected() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(org(ORG_ID, OrgOperationCodeMapper.ORG));
        when(orgTreeConfigDomainService.isDefaultTreeOrg(TENANT, ORG_ID)).thenReturn(true);
        when(orgTreeConfigDomainService.resolveDefaultTreeOrgIds(TENANT)).thenReturn(List.of(1L, ORG_ID));
        when(orgTreeConfigDomainService.findUsersLosingDefaultHome(eq(TENANT), any(), any()))
            .thenReturn(Set.of(USER_ID));

        assertThatThrownBy(() -> service.removeUserFromOrg(USER_ID, ORG_ID))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("移除后用户在默认组织树无归属关系");
        verify(userOrgDomainService, never()).deleteByUserIdAndOrgId(anyLong(), anyLong(), anyLong());
        // 守卫读与删除均在 SYS_ORG 树锁内（claude 外评 P2：与组织结构写/树配置守卫串行）
        verify(treeWriteLockSupport).lockTreeWrites(TENANT,
            TreeWriteLockSupport.TreeLockTarget.SYS_ORG);
    }

    @Test
    @DisplayName("默认树内移除且用户仍有其他默认树归属 → 放行删除关系")
    void removeWithRetainedDefaultHomeAllowed() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(org(ORG_ID, OrgOperationCodeMapper.ORG));
        when(orgTreeConfigDomainService.isDefaultTreeOrg(TENANT, ORG_ID)).thenReturn(true);
        when(orgTreeConfigDomainService.resolveDefaultTreeOrgIds(TENANT)).thenReturn(List.of(1L, ORG_ID));
        when(orgTreeConfigDomainService.findUsersLosingDefaultHome(eq(TENANT), any(), any()))
            .thenReturn(Set.of());
        when(localProjectionDomainService.findAdminUserId(TENANT, USER_ID)).thenReturn(null);
        when(localProjectionDomainService.unbindUserOrg(eq(TENANT), eq(USER_ID), eq(ORG_ID), eq("ORG"), any()))
            .thenReturn(null);

        service.removeUserFromOrg(USER_ID, ORG_ID);

        verify(userOrgDomainService).deleteByUserIdAndOrgId(TENANT, USER_ID, ORG_ID);
    }

    @Test
    @DisplayName("非默认树组织移除 → 走 ORG 实例门禁分支，不做默认树归属判定、不展开默认树")
    void removeNonDefaultTreeOrgSkipsDefaultHomeGuard() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(org(ORG_ID, OrgOperationCodeMapper.POSITION));
        when(orgTreeConfigDomainService.isDefaultTreeOrg(TENANT, ORG_ID)).thenReturn(false);
        when(localProjectionDomainService.findAdminUserId(TENANT, USER_ID)).thenReturn(null);
        when(localProjectionDomainService.unbindUserOrg(eq(TENANT), eq(USER_ID), eq(ORG_ID), eq("POSITION"), any()))
            .thenReturn(null);

        service.removeUserFromOrg(USER_ID, ORG_ID);

        verify(orgTreeConfigDomainService, never()).findUsersLosingDefaultHome(anyLong(), any(), any());
        verify(orgTreeConfigDomainService, never()).resolveDefaultTreeOrgIds(anyLong());
        verify(userOrgDomainService).deleteByUserIdAndOrgId(TENANT, USER_ID, ORG_ID);
    }

    @Test
    @DisplayName("目标组织不存在 → 拒绝（ORG_NOT_FOUND）")
    void removeWithMissingOrgRejected() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.removeUserFromOrg(USER_ID, ORG_ID))
            .isInstanceOf(BizException.class)
            .hasMessageContaining("org not found");
    }

    // ==================== assignUserToOrgs ====================

    private void stubOrgs(Map<Long, SysOrg> orgs) {
        when(orgDomainService.batchSelectValidByIdsMap(eq(TENANT), anySet())).thenReturn(orgs);
    }

    private void stubTrees(Map<Long, SysOrgTreeConfig> trees) {
        when(orgTreeConfigDomainService.resolveTreeConfigs(eq(TENANT), any())).thenReturn(trees);
    }

    @SuppressWarnings("unchecked")
    private List<SysUserOrg> captureInserted() {
        ArgumentCaptor<List<SysUserOrg>> captor = ArgumentCaptor.forClass(List.class);
        verify(userOrgDomainService).insertBatch(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("新增关系行按组织所属树落 tree_config_id；未指定主组织时全部非主")
    void assignWritesTreeConfigIdPerOrgTree() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG),
            ORG_B, org(ORG_B, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true), ORG_B, treeConfig(TREE_OTHER, false)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A, ORG_B), null));

        List<SysUserOrg> inserted = captureInserted();
        assertThat(inserted).extracting(SysUserOrg::getOrgId, SysUserOrg::getTreeConfigId, SysUserOrg::getIsPrimary)
            .containsExactly(
                tuple(ORG_A, TREE_DEFAULT, false),
                tuple(ORG_B, TREE_OTHER, false));
    }

    @Test
    @DisplayName("游离组织（树配置无法解析）→ 整批拒绝，不写关系行")
    void assignRejectsDetachedOrg() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG)));
        when(orgTreeConfigDomainService.resolveTreeConfigs(eq(TENANT), any()))
            .thenThrow(new BizException(AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED.getCode(),
                "ORG_TREE_ROOT_NOT_RESOLVED"));

        assertThatThrownBy(() -> service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), null)))
            .isInstanceOf(BizException.class)
            .hasFieldOrPropertyWithValue("errorCode", AccessErrorCode.ORG_TREE_ROOT_NOT_RESOLVED.getCode());
        verify(userOrgDomainService, never()).insertBatch(any());
    }

    @Test
    @DisplayName("single_assoc 树：树内已有组织归属 + 本次新增 > 1 → 拒绝 10106")
    void singleAssocRejectsSecondOrgInTheSameTree() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG),
            ORG_X, org(ORG_X, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of(relation(ORG_X, TREE_DEFAULT)));

        assertThatThrownBy(() -> service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), null)))
            .isInstanceOf(BizException.class)
            .hasFieldOrPropertyWithValue("errorCode", AccessErrorCode.ORG_SINGLE_ASSOC_VIOLATION.getCode());
        verify(userOrgDomainService, never()).insertBatch(any());
    }

    @Test
    @DisplayName("非 single_assoc 树：树内已有归属仍可追加")
    void nonSingleAssocTreeAllowsMultipleOrgs() {
        stubOrgs(Map.of(ORG_B, org(ORG_B, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_B, treeConfig(TREE_OTHER, false)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of(relation(ORG_X, TREE_OTHER)));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_B), null));

        assertThat(captureInserted()).extracting(SysUserOrg::getOrgId).containsExactly(ORG_B);
    }

    @Test
    @DisplayName("single_assoc 树：树内已有的是岗位关系 → 不计入归属数，仍可追加普通组织")
    void singleAssocIgnoresExistingPositionRelation() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG),
            ORG_X, org(ORG_X, OrgOperationCodeMapper.POSITION)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of(relation(ORG_X, TREE_DEFAULT)));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), null));

        assertThat(captureInserted()).extracting(SysUserOrg::getOrgId).containsExactly(ORG_A);
    }

    @Test
    @DisplayName("single_assoc 树：一次追加两个岗位 → 岗位不触发校验，放行且不回查已有组织类型")
    void singleAssocIgnoresPositionRequests() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.POSITION),
            ORG_B, org(ORG_B, OrgOperationCodeMapper.POSITION)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true), ORG_B, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A, ORG_B), null));

        assertThat(captureInserted()).hasSize(2);
    }

    @Test
    @DisplayName("single_assoc 树：请求的组织已是用户在该树的现有归属 → 幂等忽略，不误拒")
    void singleAssocExistingRelationIsIdempotent() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of(relation(ORG_A, TREE_DEFAULT)));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), null));

        verify(userOrgDomainService, never()).insertBatch(any());
    }

    @Test
    @DisplayName("主组织仅默认树生效：primaryOrgId 指向非默认树组织 → 关系行一律非主，不触主标记写入")
    void primaryIgnoredWhenOutsideDefaultTree() {
        stubOrgs(Map.of(ORG_B, org(ORG_B, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_B, treeConfig(TREE_OTHER, false)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());
        when(orgTreeConfigDomainService.findDefaultTreeConfig(TENANT)).thenReturn(treeConfig(TREE_DEFAULT, true));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_B), ORG_B));

        assertThat(captureInserted()).extracting(SysUserOrg::getIsPrimary).containsExactly(false);
        verify(userOrgDomainService, never()).clearPrimaryInTree(anyLong(), anyLong(), anyLong());
        verify(userOrgDomainService, never()).setPrimaryOrgInTree(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("默认树内新增主组织：先清同树旧主再写新主关系行（唯一部分索引不允许两行并存）")
    void primaryInDefaultTreeClearsOldPrimaryBeforeInsert() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());
        when(orgTreeConfigDomainService.findDefaultTreeConfig(TENANT)).thenReturn(treeConfig(TREE_DEFAULT, true));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), ORG_A));

        assertThat(captureInserted()).extracting(SysUserOrg::getIsPrimary).containsExactly(true);
        InOrder order = inOrder(userOrgDomainService);
        order.verify(userOrgDomainService).clearPrimaryInTree(TENANT, USER_ID, TREE_DEFAULT);
        order.verify(userOrgDomainService).insertBatch(any());
        verify(userOrgDomainService, never()).setPrimaryOrgInTree(anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("无默认树语义（无默认配置 / 默认树根失联）→ primaryOrgId 不生效，关系行一律非主")
    void primaryIgnoredWhenNoDefaultTree() {
        stubOrgs(Map.of(ORG_A, org(ORG_A, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_A, treeConfig(TREE_DEFAULT, true)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());
        when(orgTreeConfigDomainService.findDefaultTreeConfig(TENANT)).thenReturn(null);

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_A), ORG_A));

        assertThat(captureInserted()).extracting(SysUserOrg::getIsPrimary).containsExactly(false);
        verify(userOrgDomainService, never()).clearPrimaryInTree(anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("primaryOrgId 指向用户已有的默认树关系 → 仅在该树内切换主标记")
    void primaryPointingToExistingRelationSwitchesWithinTree() {
        stubOrgs(Map.of(ORG_B, org(ORG_B, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_B, treeConfig(TREE_OTHER, false)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID))
            .thenReturn(List.of(relation(ORG_X, TREE_DEFAULT)));
        when(orgTreeConfigDomainService.findDefaultTreeConfig(TENANT)).thenReturn(treeConfig(TREE_DEFAULT, true));

        service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_B), ORG_X));

        verify(userOrgDomainService).setPrimaryOrgInTree(TENANT, USER_ID, ORG_X, TREE_DEFAULT);
    }

    @Test
    @DisplayName("primaryOrgId 既不在 orgIds 内也不是用户已有关系 → 拒绝 11015（旧行为：清掉旧主又置不上新主）")
    void primaryOutsideOrgIdsAndRelationsRejected() {
        stubOrgs(Map.of(ORG_B, org(ORG_B, OrgOperationCodeMapper.ORG)));
        stubTrees(Map.of(ORG_B, treeConfig(TREE_OTHER, false)));
        when(userOrgDomainService.findByUserId(TENANT, USER_ID)).thenReturn(List.of());

        assertThatThrownBy(() -> service.assignUserToOrgs(new UserOrgAssignReq(USER_ID, List.of(ORG_B), 999L)))
            .isInstanceOf(BizException.class)
            .hasFieldOrPropertyWithValue("errorCode", AccessErrorCode.USER_ORG_RELATION_NOT_FOUND.getCode());
        verify(userOrgDomainService, never()).insertBatch(any());
        verify(userOrgDomainService, never()).clearPrimaryInTree(anyLong(), anyLong(), anyLong());
    }
}
