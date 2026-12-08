package cn.ac.fage.accessmesh.access.domain.service.impl;

import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainCreateReq;
import cn.ac.fage.accessmesh.access.domain.dto.req.BizDomainUpdateReq;
import cn.ac.fage.accessmesh.access.domain.dto.resp.BizDomainResp;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomainResourceType;
import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainResourceTypeMapper;
import cn.ac.fage.accessmesh.access.domain.service.BizDomainAppService;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.query.QueryGate;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.RequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.TenantContextHolder;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.it.ItInfra;
import cn.ac.fage.accessmesh.access.type.entity.TypeDefinition;
import cn.ac.fage.accessmesh.access.type.service.domain.TypeDefinitionDomainService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 业务域与结构化资源类型归类真库回归锁（T-ACCESS-169：淘汰 {@code domain_config}，
 * 验证 {@code biz_domain.classification_declared} 与 {@code biz_domain_resource_type} 约束、
 * AppService 完整写路径、多域重叠确定性排序与行锁串行化）。
 */
@Tag("testcontainers")
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@TestPropertySource(properties = {
    "spring.config.import=optional:classpath:/test-nacos-dummy.yml",
    "spring.cloud.nacos.config.enabled=false",
    "spring.cloud.nacos.config.import-check.enabled=false",
    "spring.cloud.nacos.discovery.enabled=false",
    "accessmesh.sync.scheduler.enabled=false", "access.tenant.gate-repair.enabled=false",
    "mybatis-flex.configuration.map-underscore-to-camel-case=true",
    "logging.level.cn.ac.fage.accessmesh=WARN",
})
class BizDomainClassificationPgIT {

    private static final Long TENANT = 1L;

    @MockitoBean
    private QueryGate queryGate;

    @BeforeEach
    void bindTenantContext() {
        TenantContextHolder.setTenantId(TENANT);
        AccessRequestContext.bind(RequestContext.user(TENANT, 1L));
        when(queryGate.hasPermissionByCode(any(), any(), any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void clearTenantContext() {
        AccessRequestContext.clear();
        TenantContextHolder.clear();
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        ItInfra.register(registry, BizDomainClassificationPgIT.class);
    }

    @Autowired
    private BizDomainAppService bizDomainAppService;

    @Autowired
    private BizDomainMapper bizDomainMapper;

    @Autowired
    private BizDomainResourceTypeMapper bizDomainResourceTypeMapper;

    @Autowired
    private TypeDefinitionDomainService typeDefinitionDomainService;

    @Autowired
    private TypeResolutionService typeResolutionService;

    @Autowired
    private DomainClassifyService domainClassifyService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private BizDomain insertDomain(String code, boolean global, boolean classificationDeclared) {
        BizDomain domain = new BizDomain();
        domain.setTenantId(TENANT);
        domain.setCode(code);
        domain.setName(code + " 域");
        domain.setGlobal(global);
        domain.setClassificationDeclared(classificationDeclared);
        domain.setDescription("T-ACCESS-169 PgIT");
        LocalDateTime now = LocalDateTime.now();
        domain.setCreatedAt(now);
        domain.setUpdatedAt(now);
        domain.setDeleteFlag(0L);
        bizDomainMapper.insert(domain);
        return domain;
    }

    private void insertMapping(Long domainId, Long resourceTypeId) {
        BizDomainResourceType row = new BizDomainResourceType();
        row.setTenantId(TENANT);
        row.setBizDomainId(domainId);
        row.setResourceTypeId(resourceTypeId);
        row.setCreatedBy(1L);
        row.setCreatedAt(LocalDateTime.now());
        bizDomainResourceTypeMapper.insertMappings(List.of(row));
    }

    @Test
    @DisplayName("resolveDomainId/selectByCodes 在真实 PG 走通")
    void shouldResolveDomainByCodeOnRealPostgres() {
        BizDomain hr = insertDomain("PGITRESHR", false, false);
        insertDomain("PGITRESORDER", false, false);

        assertThat(typeResolutionService.resolveDomainId(TENANT, "PGITRESHR")).isEqualTo(hr.getId());
        assertThat(typeResolutionService.resolveDomainId(TENANT, "PGITRESNOPE")).isNull();

        List<BizDomain> batch = bizDomainMapper.selectByCodes(TENANT,
            Set.of("PGITRESHR", "PGITRESORDER", "PGITRESNOPE"));
        assertThat(batch).extracting(BizDomain::getCode)
            .containsExactlyInAnyOrder("PGITRESHR", "PGITRESORDER");
    }

    @Test
    @DisplayName("AppService 完整写路径真库锁：create 归类、update 保护/替换/清空、有映射拒删与清空后可删")
    void shouldRunFullAppServiceWriteLifecycleOnRealPostgres() {
        BizDomainResp created = bizDomainAppService.createBizDomain(TENANT,
            new BizDomainCreateReq("PGIT_APP_FIN", "财务域", "desc", false, true, List.of("menu", "ORG")), 1L);
        assertThat(created.classificationDeclared()).isTrue();
        assertThat(created.resourceTypeCodes()).containsExactly("MENU", "ORG");

        // update 只传 classificationDeclared=true 省略 resourceTypeCodes 必须 20044 拒绝且保留原映射
        assertThatThrownBy(() -> bizDomainAppService.updateBizDomain(TENANT,
            new BizDomainUpdateReq("PGIT_APP_FIN", "财务域改名", null, true, null), 1L))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(AccessErrorCode.PERM_INVALID_PARAM.getCode());
        assertThat(bizDomainAppService.getBizDomain(TENANT, "PGIT_APP_FIN").resourceTypeCodes())
            .containsExactly("MENU", "ORG");

        // 存在映射时删除必须 20051 拒绝
        assertThatThrownBy(() -> bizDomainAppService.deleteBizDomainsByIds(TENANT, List.of(created.id()), 1L))
            .isInstanceOf(BizException.class)
            .extracting("errorCode").isEqualTo(AccessErrorCode.DOMAIN_DELETE_CONFLICT.getCode());

        // 显式传空数组 [] 清空映射后允许删除
        BizDomainResp cleared = bizDomainAppService.updateBizDomain(TENANT,
            new BizDomainUpdateReq("PGIT_APP_FIN", null, null, true, List.of()), 1L);
        assertThat(cleared.classificationDeclared()).isTrue();
        assertThat(cleared.resourceTypeCodes()).isEmpty();

        bizDomainAppService.deleteBizDomainsByIds(TENANT, List.of(created.id()), 1L);
        assertThat(bizDomainAppService.getBizDomain(TENANT, "PGIT_APP_FIN")).isNull();
    }

    @Test
    @DisplayName("biz_domain_resource_type 归类查询、多域重叠按 id ASC 确定性归属与清理")
    void shouldPersistClassificationMappingsAndResolveOverlapDeterministically() {
        BizDomain first = insertDomain("PGIT_CLS_FIRST", false, true);
        BizDomain second = insertDomain("PGIT_CLS_SECOND", false, true);
        TypeDefinition orgType = typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, Set.of("ORG")).get(0);

        insertMapping(first.getId(), orgType.getId());
        insertMapping(second.getId(), orgType.getId());

        assertThat(bizDomainResourceTypeMapper.selectByDomainIds(TENANT, Set.of(first.getId()))).hasSize(1);
        assertThat(bizDomainResourceTypeMapper.selectByDomainIds(TENANT, Set.of(first.getId(), second.getId())))
            .hasSize(2);

        Map<String, Long> domainIds = domainClassifyService.findDomainIdsByTypeCodes(TENANT, Set.of("org"));
        assertThat(domainIds).containsEntry("org", Math.min(first.getId(), second.getId()));
        assertThat(domainClassifyService.preloadCoveredTypeCodes(TENANT, DomainQueryMode.GLOBAL_PLUS, "PGIT_CLS_FIRST"))
            .contains("ORG");

        bizDomainResourceTypeMapper.deleteByDomainId(TENANT, first.getId());
        bizDomainResourceTypeMapper.deleteByDomainId(TENANT, second.getId());
        assertThat(bizDomainResourceTypeMapper.selectByDomainIds(TENANT, Set.of(first.getId(), second.getId())))
            .isEmpty();
    }

    @Test
    @DisplayName("全局域显式声明分类范围时，findDomainIdsByTypeCodes 不再对未声明类型兜底归到全局域")
    void shouldExcludeUnclaimedTypesWhenGlobalDomainClassificationDeclared() {
        BizDomain existingGlobal = bizDomainMapper.selectGlobalByTenant(TENANT);
        boolean createdGlobal = existingGlobal == null;
        Boolean prevDeclared = existingGlobal == null ? null : existingGlobal.getClassificationDeclared();
        BizDomain globalDomain = createdGlobal ? insertDomain("PGIT_GLB_DECL", true, true) : existingGlobal;
        if (!createdGlobal) {
            globalDomain.setClassificationDeclared(true);
            globalDomain.setUpdatedAt(LocalDateTime.now());
            bizDomainMapper.update(globalDomain);
        }
        BizDomain bizDomain = insertDomain("PGIT_BIZ_DECL", false, true);
        try {
            TypeDefinition menuType = typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, Set.of("MENU")).get(0);
            TypeDefinition orgType = typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, Set.of("ORG")).get(0);
            insertMapping(globalDomain.getId(), menuType.getId());
            insertMapping(bizDomain.getId(), orgType.getId());

            Map<String, Long> domainIds = domainClassifyService.findDomainIdsByTypeCodes(
                TENANT, Set.of("MENU", "ORG", "API"));
            assertThat(domainIds)
                .containsEntry("MENU", globalDomain.getId())
                .containsEntry("ORG", bizDomain.getId())
                .doesNotContainKey("API");
        } finally {
            bizDomainResourceTypeMapper.deleteByDomainId(TENANT, globalDomain.getId());
            bizDomainResourceTypeMapper.deleteByDomainId(TENANT, bizDomain.getId());
            if (createdGlobal) {
                bizDomainMapper.softDeleteBatch(TENANT, List.of(globalDomain.getId()), LocalDateTime.now());
            } else {
                globalDomain.setClassificationDeclared(prevDeclared);
                globalDomain.setUpdatedAt(LocalDateTime.now());
                bizDomainMapper.update(globalDomain);
            }
            bizDomainMapper.softDeleteBatch(TENANT, List.of(bizDomain.getId()), LocalDateTime.now());
        }
    }

    @Test
    @DisplayName("uk_biz_domain_resource_type：同租户+域+类型双插被拒")
    void shouldRejectDuplicateDomainResourceTypeByUniqueIndex() {
        BizDomain domain = insertDomain("PGITUKMAP", false, true);
        TypeDefinition menuType = typeDefinitionDomainService.selectResourceTypesByCodes(TENANT, Set.of("MENU")).get(0);

        insertMapping(domain.getId(), menuType.getId());

        assertThatThrownBy(() -> insertMapping(domain.getId(), menuType.getId()))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uk_biz_domain_resource_type");

        bizDomainResourceTypeMapper.deleteByDomainId(TENANT, domain.getId());
    }

    @Test
    @DisplayName("写链路真库锁：insert 落库（global/classification_declared=false）+ update 空串清空 / null 忽略")
    void shouldPersistCreateAndUpdateSemanticsOnRealPostgres() {
        insertDomain("PGITWRI", false, false);

        BizDomain inserted = bizDomainMapper.selectByCode(TENANT, "PGITWRI");
        assertThat(inserted).isNotNull();
        assertThat(inserted.getGlobal()).isFalse();
        assertThat(inserted.getClassificationDeclared()).isFalse();
        assertThat(inserted.getName()).isEqualTo("PGITWRI 域");

        inserted.setDescription("");
        inserted.setUpdatedAt(LocalDateTime.now());
        bizDomainMapper.update(inserted);
        assertThat(bizDomainMapper.selectByCode(TENANT, "PGITWRI").getDescription()).isEmpty();

        inserted.setDescription(null);
        inserted.setUpdatedAt(LocalDateTime.now());
        bizDomainMapper.update(inserted);
        assertThat(bizDomainMapper.selectByCode(TENANT, "PGITWRI").getDescription()).isEmpty();
    }

    @Test
    @DisplayName("list keyword 过滤与 ORDER BY code, id 分页")
    void shouldFilterAndPageBizDomainsOnRealPostgres() {
        insertDomain("PGITPAGEAALPHA", false, false);
        insertDomain("PGITPAGEBBETA", false, false);
        insertDomain("PGITPAGEAGLOBAL", false, false);

        assertThat(bizDomainMapper.countByCondition(TENANT, null)).isGreaterThanOrEqualTo(3);
        assertThat(bizDomainMapper.countByCondition(TENANT, "PGITPAGEA")).isEqualTo(2);

        List<BizDomain> page = bizDomainMapper.selectPageByCondition(TENANT, "PGITPAGE", 2, 0);
        assertThat(page).extracting(BizDomain::getCode)
            .containsExactly("PGITPAGEAALPHA", "PGITPAGEAGLOBAL");

        List<BizDomain> page2 = bizDomainMapper.selectPageByCondition(TENANT, "PGITPAGE", 2, 2);
        assertThat(page2).extracting(BizDomain::getCode)
            .containsExactly("PGITPAGEBBETA");
    }

    @Test
    @DisplayName("uk_biz_domain_global：每租户仅一个有效全局域")
    void shouldEnforceGlobalDomainUniqueIndex() {
        insertDomain("PGITGLBONE", true, false);

        assertThatThrownBy(() -> insertDomain("PGITGLBTWO", true, false))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasMessageContaining("uk_biz_domain_global");
    }

    @Test
    @DisplayName("域行锁串行化：remove 持锁软删期间 update 的 FOR UPDATE 解析阻塞，提交后读到软删返 null")
    void shouldSerializeRemoveAndUpdateViaDomainRowLock() throws Exception {
        BizDomain domain = insertDomain("PGITLOCKS", false, false);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch removeLocked = new CountDownLatch(1);
            CountDownLatch releaseRemove = new CountDownLatch(1);

            Future<?> removeTx = executor.submit(() -> transactionTemplate.execute(status -> {
                assertThat(bizDomainMapper.selectValidByIdsForUpdate(TENANT, Set.of(domain.getId())))
                    .hasSize(1);
                removeLocked.countDown();
                try {
                    releaseRemove.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                bizDomainMapper.softDeleteBatch(TENANT, List.of(domain.getId()), LocalDateTime.now());
                return null;
            }));
            assertThat(removeLocked.await(5, TimeUnit.SECONDS)).isTrue();

            Future<BizDomain> saveResolve = executor.submit(() ->
                transactionTemplate.execute(status ->
                    bizDomainMapper.selectByCodeForUpdate(TENANT, "PGITLOCKS")));

            assertThatThrownBy(() -> saveResolve.get(300, TimeUnit.MILLISECONDS))
                .isInstanceOf(TimeoutException.class);

            releaseRemove.countDown();
            removeTx.get(5, TimeUnit.SECONDS);
            assertThat(saveResolve.get(5, TimeUnit.SECONDS)).isNull();
        } finally {
            executor.shutdownNow();
        }
    }
}
