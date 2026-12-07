package cn.ac.fage.accessmesh.access.org.service.impl;

import cn.ac.fage.accessmesh.access.engine.AdminPermissionValidator;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.org.dto.resp.OrgResp;
import cn.ac.fage.accessmesh.access.org.entity.SysOrg;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgMapper;
import cn.ac.fage.accessmesh.access.org.mapper.SysOrgTreeConfigMapper;
import cn.ac.fage.accessmesh.access.org.mapper.SysUserOrgMapper;
import cn.ac.fage.accessmesh.access.org.service.OrgVisibilityQueryAppService;
import cn.ac.fage.accessmesh.access.org.service.OrgWriteAppService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgDomainService;
import cn.ac.fage.accessmesh.access.org.service.domain.OrgTreeConfigDomainService;
import cn.ac.fage.accessmesh.access.user.service.domain.UserDomainService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 组织读面 orgType 线格式。
 * <p>
 * {@code sys_org.org_type} 已收紧为 {@code SMALLINT NOT NULL CHECK (org_type IN (1, 2))}（T-ACCESS-170），
 * 读面直接透出列值，不再有字符串解析与历史标签归一——Q-066 登记的「null 列 / 历史标签致
 * NumberFormatException」脏数据面随列类型收敛消失。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class OrgAppServiceImplTest {

    private static final Long TENANT = 1L;
    private static final Long ORG_ID = 10L;

    @Mock private SysOrgMapper orgMapper;
    @Mock private SysOrgTreeConfigMapper treeConfigMapper;
    @Mock private OrgTreeConfigDomainService treeConfigDomainService;
    @Mock private OrgDomainService orgDomainService;
    @Mock private AdminPermissionValidator permissionValidator;
    @Mock private OrgWriteAppService orgWriteAppService;
    @Mock private SysUserOrgMapper userOrgMapper;
    @Mock private UserDomainService userDomainService;
    @Mock private OrgVisibilityQueryAppService orgVisibilityQueryService;

    private OrgAppServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new OrgAppServiceImpl(orgMapper, treeConfigMapper, treeConfigDomainService,
            orgDomainService, permissionValidator, orgWriteAppService, userOrgMapper,
            userDomainService, orgVisibilityQueryService);
        TenantContextHolder.setTenantId(TENANT);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    private SysOrg org(Integer orgType) {
        SysOrg org = new SysOrg();
        org.setId(ORG_ID);
        org.setOrgType(orgType);
        org.setName("默认组织");
        org.setParentId(null);
        return org;
    }

    @Test
    @DisplayName("orgType 列值直接透出线格式（Integer，不经字符串解析）")
    void getOrg_passesOrgTypeThrough() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(org(2));

        OrgResp resp = service.getOrg(ORG_ID);

        assertThat(resp.orgType()).isEqualTo(2);
    }

    @Test
    @DisplayName("实体字段缺省（null）→ orgType 组装为 null，读取不中断")
    void getOrg_nullOrgType_degradesToNull() {
        when(orgDomainService.selectValidById(TENANT, ORG_ID)).thenReturn(org(null));

        OrgResp resp = service.getOrg(ORG_ID);

        assertThat(resp.orgType()).isNull();
    }
}
