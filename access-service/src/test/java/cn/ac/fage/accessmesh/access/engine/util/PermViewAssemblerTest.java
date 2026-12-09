package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceDescription;
import cn.ac.fage.accessmesh.access.engine.executor.ResourceListResult;
import cn.ac.fage.accessmesh.access.domain.entity.BizDomain;
import cn.ac.fage.accessmesh.access.domain.mapper.BizDomainMapper;
import cn.ac.fage.accessmesh.access.domain.service.domain.DomainClassifyService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation.CHILD;
import static cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation.OPERATION_COVERAGE;
import static cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation.ORIGINAL;
import static cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry.Derivation.PARENT;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 权限视图装配器测试（登录权限串唯一存续消费面的域归属映射构建；
 * T-ACCESS-173 起消费范围与资源执行器的可访问资源清单结果）
 */
@ExtendWith(MockitoExtension.class)
class PermViewAssemblerTest {

    @Mock private TypeResolutionService typeResolutionService;
    @Mock private DomainClassifyService domainClassifyService;
    @Mock private BizDomainMapper bizDomainMapper;

    private PermViewAssembler assembler;

    @BeforeEach
    void setUp() {
        assembler = new PermViewAssembler(typeResolutionService, domainClassifyService, bizDomainMapper);
    }

    /**
     * T-PERM-060 回归锁：buildDomainCodeMap 对 distinct typeCode 必须一次批量反查
     * （findDomainIdsByTypeCodes 收全集），禁止退回逐类型点查——
     * 登录权限串热路径上逐类型点查按 distinct 类型数 ×3 放大（类型数无硬上限，
     * schema 预置 25 类且可自定义新增；旧实现下本用例必失败）。
     */
    @Test
    void shouldResolveDomainIdsForAllDistinctTypeCodesInSingleBatchCall() {
        // MENU 两行（res-200/201 同类型去重）+ DEPT 一行（res-300）
        ResourceListResult result = listResult(
            List.of(entry(401L, 200L, 1), entry(402L, 201L, 1), entry(403L, 300L, 2)),
            Map.of(
                200L, resource(200L, 1, "menu:list"),
                201L, resource(201L, 1, "menu:detail"),
                300L, resource(300L, 2, "dept-a")),
            List.of(), Map.of(1, "MENU", 2, "DEPT"));

        when(domainClassifyService.findDomainIdsByTypeCodes(1L, Set.of("MENU", "DEPT")))
            .thenReturn(Map.of("MENU", 10L, "DEPT", 20L));
        when(bizDomainMapper.selectValidByIds(1L, Set.of(10L, 20L))).thenReturn(List.of(
            domain(10L, "OPS"), domain(20L, "HR")));

        cn.ac.fage.accessmesh.access.engine.dto.PermViewResult view = assembler.assemble(1L, result, null);

        assertEquals(Map.of(200L, "OPS", 201L, "OPS", 300L, "HR"), view.getDomainCodeMap());
        verify(domainClassifyService, times(1)).findDomainIdsByTypeCodes(1L, Set.of("MENU", "DEPT"));
        // 资源类型码取执行器结果已解析的映射，装配器不二次解析
        verifyNoInteractions(typeResolutionService);
    }

    /**
     * 批量映射缺 key（类型未被具体域认领）= 该资源不进 domainCodeMap，
     * 与逐类型点查返回 null 的旧语义一致。
     */
    @Test
    void shouldSkipResourcesWhoseTypeIsMissingFromBatchDomainMap() {
        ResourceListResult result = listResult(
            List.of(entry(401L, 200L, 1), entry(403L, 300L, 2)),
            Map.of(
                200L, resource(200L, 1, "menu:list"),
                300L, resource(300L, 2, "dept-a")),
            List.of(), Map.of(1, "MENU", 2, "DEPT"));

        // DEPT 未被认领：批量映射缺 key
        when(domainClassifyService.findDomainIdsByTypeCodes(1L, Set.of("MENU", "DEPT")))
            .thenReturn(Map.of("MENU", 10L));
        when(bizDomainMapper.selectValidByIds(1L, Set.of(10L))).thenReturn(List.of(domain(10L, "OPS")));

        cn.ac.fage.accessmesh.access.engine.dto.PermViewResult view = assembler.assemble(1L, result, null);

        assertEquals(Map.of(200L, "OPS"), view.getDomainCodeMap());
    }

    /**
     * T-PERM-091 复评回归锁（设计 §6.4 方向优先）：资源 100 授 UPDATE（覆盖 VIEW）展开到
     * 父 90/子 110 后，父/子投影行不得被事实过滤丢弃——事实↔投影按源授权行
     * （sourcePermissionId↔permissionId）关联，displayedEntityId 是展示资源不作关联键。
     * 旧实现把 displayedEntityId 拼进来源键，展开行与事实 resourceEntityId 错配被整批
     * 删除，本用例必失败。
     */
    @Test
    void shouldKeepParentAndChildExpansionEntriesJoinedBySourcePermission() {
        GrantFact source = new GrantFact(401L, 20L, 1, 100L, 2L,
            false, false, null, false, null, "MANUAL");
        ResourceListResult result = expanded(List.of(source),
            List.of(
                eff(401L, 100L, ORIGINAL, "UPDATE", "UPDATE", 2L),
                eff(401L, 100L, OPERATION_COVERAGE, "UPDATE", "VIEW", 1L),
                eff(401L, 90L, PARENT, "UPDATE", "UPDATE", 2L),
                eff(401L, 90L, PARENT, "UPDATE", "VIEW", 1L),
                eff(401L, 110L, CHILD, "UPDATE", "UPDATE", 2L),
                eff(401L, 110L, CHILD, "UPDATE", "VIEW", 1L)),
            Map.of(1, "MENU"));

        cn.ac.fage.accessmesh.access.engine.dto.PermViewResult view = assembler.assemble(1L, result, null);

        // 六行投影全部保留：源资源 2 行（ORIGINAL＋OPERATION_COVERAGE）＋父 2 行＋子 2 行
        assertEquals(6, view.getEffectiveOperationEntries().size());
        // 方向优先：父/子行保持 PARENT/CHILD，不因操作覆盖被改标或筛掉
        Map<Long, List<String>> derivationsByEntity = view.getEffectiveOperationEntries().stream()
            .collect(Collectors.groupingBy(
                EffectiveOperationEntry::displayedEntityId,
                Collectors.mapping(
                    e -> e.derivation() + ":" + e.operationCode(),
                    Collectors.toList())));
        assertEquals(Map.of(
            100L, List.of("ORIGINAL:UPDATE", "OPERATION_COVERAGE:VIEW"),
            90L, List.of("PARENT:UPDATE", "PARENT:VIEW"),
            110L, List.of("CHILD:UPDATE", "CHILD:VIEW")), derivationsByEntity);
        // 展示投影原样透传：源资源自身＋展开到的父/子实例
        assertEquals(List.of(
            "ORIGINAL:100", "PARENT:90", "CHILD:110"), view.getPresentation().stream()
            .map(entry -> entry.derivation() + ":" + entry.displayedEntityId())
            .toList());
    }

    /**
     * 方向优先下的操作码过滤：筛 VIEW 时三个展示资源上的 VIEW 行都保留（OPERATION_COVERAGE
     * ＋PARENT＋CHILD），不以 derivation==OPERATION_COVERAGE 作唯一筛选（设计 §6.4）。
     */
    @Test
    void shouldMatchOperationCodeAcrossAllDerivationsWhenFilteringByOperation() {
        GrantFact source = new GrantFact(401L, 20L, 1, 100L, 2L,
            false, false, null, false, null, "MANUAL");
        ResourceListResult result = expanded(List.of(source),
            List.of(
                eff(401L, 100L, ORIGINAL, "UPDATE", "UPDATE", 2L),
                eff(401L, 100L, OPERATION_COVERAGE, "UPDATE", "VIEW", 1L),
                eff(401L, 90L, PARENT, "UPDATE", "UPDATE", 2L),
                eff(401L, 90L, PARENT, "UPDATE", "VIEW", 1L),
                eff(401L, 110L, CHILD, "UPDATE", "UPDATE", 2L),
                eff(401L, 110L, CHILD, "UPDATE", "VIEW", 1L)),
            Map.of(1, "MENU"));
        cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter filter =
            new cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter();
        filter.setOperationCodes(Set.of("VIEW"));

        cn.ac.fage.accessmesh.access.engine.dto.PermViewResult view = assembler.assemble(1L, result, filter);

        // 覆盖出的 VIEW 在全部三个派生来源上被识别（旧实现仅剩源资源 OPERATION_COVERAGE 一行）
        assertEquals(3, view.getEffectiveOperationEntries().size());
        assertEquals(List.of("OPERATION_COVERAGE", "PARENT", "CHILD"),
            view.getEffectiveOperationEntries().stream()
                .map(e -> e.derivation().name())
                .toList());
        // 事实经 VIEW 投影命中，不被操作码过滤删掉
        assertEquals(1, view.getEntries().size());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("展示投影与过滤后条目同源收敛：白名单外父类型的 CHILD 展开行不得泄漏到 PermViewResult")
    void assembleShouldFilterPresentationByRetainedSourceEntries() {
        // 501 落在白名单类型 REPORT（resourceType=1），502 落在白名单外类型 FOLDER（resourceType=2）
        GrantFact reportFact = entry(501L, 100L, 1);
        GrantFact folderFact = entry(502L, 200L, 2);
        Map<Long, ResourceDescription> resources = Map.of(
            100L, resource(100L, 1, "report-1"),
            200L, resource(200L, 2, "folder-1"));
        List<PresentationEntry> presentation = List.of(
            new PresentationEntry(501L, 20L, 100L, ORIGINAL),
            new PresentationEntry(501L, 20L, 101L, CHILD),
            new PresentationEntry(502L, 20L, 200L, ORIGINAL),
            new PresentationEntry(502L, 20L, 201L, CHILD));
        ResourceListResult result = listResult(List.of(reportFact, folderFact), resources, presentation, List.of(),
            Map.of(1, "REPORT", 2, "FOLDER"));
        when(domainClassifyService.findDomainIdsByTypeCodes(1L, Set.of("REPORT"))).thenReturn(Map.of());

        cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter filter =
            new cn.ac.fage.accessmesh.access.engine.dto.PermViewFilter();
        filter.setResourceTypes(Set.of("REPORT"));

        cn.ac.fage.accessmesh.access.engine.dto.PermViewResult view = assembler.assemble(1L, result, filter);

        assertEquals(List.of(501L), view.getEntries().stream().map(GrantFact::permissionId).toList());
        assertEquals(List.of(100L, 101L), view.getPresentation().stream()
            .map(PresentationEntry::displayedEntityId).toList());
    }

    // ========== 夹具（可访问资源清单结果构造） ==========

    private ResourceListResult listResult(List<GrantFact> facts, Map<Long, ResourceDescription> resources,
                                          List<EffectiveOperationEntry> effectiveOperations,
                                          Map<Integer, String> resourceTypeCodes) {
        // 不做展示展开：展示投影只有保留事实自身
        return listResult(facts, resources,
            facts.stream().map(fact -> new PresentationEntry(fact.permissionId(), fact.roleId(),
                fact.resourceEntityId(), ORIGINAL)).toList(), effectiveOperations, resourceTypeCodes);
    }

    /** 资源 100 的授权展开到父 90/子 110 的展示投影。 */
    private ResourceListResult expanded(List<GrantFact> facts,
                                        List<EffectiveOperationEntry> effectiveOperations,
                                        Map<Integer, String> resourceTypeCodes) {
        return listResult(facts, Map.of(),
            List.of(new PresentationEntry(401L, 20L, 100L, ORIGINAL),
                new PresentationEntry(401L, 20L, 90L, PARENT),
                new PresentationEntry(401L, 20L, 110L, CHILD)),
            effectiveOperations, resourceTypeCodes);
    }

    private ResourceListResult listResult(List<GrantFact> facts, Map<Long, ResourceDescription> resources,
                                          List<PresentationEntry> presentation,
                                          List<EffectiveOperationEntry> effectiveOperations,
                                          Map<Integer, String> resourceTypeCodes) {
        return new ResourceListResult("list-exec", LocalDateTime.now(), CollectionStatus.PRESENT, facts,
            presentation, effectiveOperations, new Descriptions(resources, Map.of(), Map.of(), Map.of()),
            resourceTypeCodes);
    }

    private static GrantFact entry(Long permissionId, Long resourceEntityId, Integer resourceType) {
        return new GrantFact(permissionId, 20L, resourceType, resourceEntityId, 1L,
            false, false, null, false, null, "MANUAL");
    }

    /** 有效操作投影行：授予 UPDATE（操作 2，经蕴含边覆盖 VIEW=操作 1）。 */
    private static EffectiveOperationEntry eff(
        Long sourcePermissionId, Long displayedEntityId, Derivation derivation,
        String grantedOperationCode, String operationCode, Long coveredOperationId) {
        return new EffectiveOperationEntry(
            sourcePermissionId, 20L, displayedEntityId, derivation, 1, 2L,
            grantedOperationCode, operationCode, coveredOperationId);
    }

    private static ResourceDescription resource(Long id, Integer resourceType, String code) {
        return new ResourceDescription(id, resourceType, code, "default", null, null, null, null, null, null, null);
    }

    private static BizDomain domain(Long id, String code) {
        BizDomain d = new BizDomain();
        d.setId(id);
        d.setCode(code);
        return d;
    }
}
