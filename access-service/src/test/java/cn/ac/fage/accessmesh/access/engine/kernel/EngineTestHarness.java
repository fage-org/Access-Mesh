package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.SubjectProfileSource;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.grant.entity.RoleResourcePermission;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionConflictRule;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConditionMapper;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConflictRuleMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConditionDomainServiceImpl;
import cn.ac.fage.accessmesh.access.rule.service.domain.impl.PermissionConflictDomainServiceImpl;
import cn.ac.fage.accessmesh.access.support.LogCapture;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 引擎单测夹具：真实共享内核与三个执行器，只有存储边界（Mapper／缓存／类型解析）被替换，
 * 条件与互斥使用真实领域实现。
 * <p>
 * 每个测试类持有一个实例（逐用例新建），不共享可变状态；证据日志捕获器随 {@link #close()} 释放。
 * </p>
 */
public final class EngineTestHarness implements AutoCloseable {

    public static final long TENANT = 1L;
    public static final long ROLE = 10L;
    /** REPORT（类型值 1）的预置操作：VIEW=11、UPDATE=12（UPDATE 覆盖 VIEW）、EXPORT=13；USER（类型值 2）：VIEW=21、UPDATE=22。 */
    public static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2004-01-02T02:00:00Z"), ZoneOffset.UTC);

    public final TypeResolutionService types = mock(TypeResolutionService.class);
    public final OperationPermissionDomainService operations = mock(OperationPermissionDomainService.class);
    public final ResourceEntityDomainService resources = mock(ResourceEntityDomainService.class);
    public final ResourceEntityMapper resourceMapper = mock(ResourceEntityMapper.class);
    public final AbstractRoleMapper roleMapper = mock(AbstractRoleMapper.class);
    public final RoleResourcePermissionMapper grants = mock(RoleResourcePermissionMapper.class);
    public final PermissionConflictRuleMapper rules = mock(PermissionConflictRuleMapper.class);
    public final PermissionConditionMapper conditionMapper = mock(PermissionConditionMapper.class);
    public final SubjectDomainService subjects = mock(SubjectDomainService.class);
    public final CacheService cache = mock(CacheService.class);
    public final ResourceAssociationDomainService associations = mock(ResourceAssociationDomainService.class);
    /** 证据日志记录器（证据不落库，T-ACCESS-164）。 */
    public final LogCapture evidenceLog = LogCapture.warn(QueryAuditCollector.class);

    /** 操作目录夹具（定义 + 蕴含边）。 */
    public final CatalogFixture catalog = new CatalogFixture();
    public final List<RoleResourcePermission> scopeRows = new ArrayList<>();
    public final List<RoleResourcePermission> instanceRows = new ArrayList<>();
    public final List<RoleResourcePermission> admissionCandidates = new ArrayList<>();
    public final List<RoleResourcePermission> admissionParents = new ArrayList<>();
    /** 按角色的整份授权清单（{@code selectValidByRoleIds} 的数据源，按请求角色过滤）。 */
    public final List<RoleResourcePermission> listRows = new ArrayList<>();

    private final EngineLimits limits;
    private final EngineKernel kernel;
    private final QueryEngineMetrics metrics;

    public EngineTestHarness() {
        this(EngineLimits.unlimited(), FIXED_CLOCK, QueryEngineMetrics.noop());
    }

    public EngineTestHarness(EngineLimits limits) {
        this(limits, FIXED_CLOCK, QueryEngineMetrics.noop());
    }

    public EngineTestHarness(QueryEngineMetrics metrics) {
        this(EngineLimits.unlimited(), FIXED_CLOCK, metrics);
    }

    public EngineTestHarness(EngineLimits limits, Clock clock, QueryEngineMetrics metrics) {
        this.limits = limits;
        this.metrics = metrics;
        catalog.add(11, 1, "VIEW");
        catalog.add(12, 1, "UPDATE", 11L);
        catalog.add(13, 1, "EXPORT");
        catalog.add(21, 2, "VIEW");
        catalog.add(22, 2, "UPDATE");
        when(types.batchResolveTypeValuesCached(eq(TENANT), eq("resource_type"), anySet())).thenAnswer(invocation -> {
            Set<String> requested = invocation.getArgument(2);
            return Map.of("REPORT", 1, "USER", 2).entrySet().stream().filter(entry -> requested.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        });
        when(types.batchResolveTypeCodesCached(eq(TENANT), eq("resource_type"), anySet())).thenAnswer(invocation -> {
            Set<Integer> requested = invocation.getArgument(2);
            return Map.of(1, "REPORT", 2, "USER").entrySet().stream().filter(entry -> requested.contains(entry.getKey()))
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        });
        catalog.stub(operations);
        when(grants.selectScopeAllPermsByOperationsBatch(eq(TENANT), anySet(), anyList()))
            .thenAnswer(invocation -> List.copyOf(scopeRows));
        when(grants.selectInstancePermsByOperationsBatch(eq(TENANT), anySet(), anySet(), anyList())).thenAnswer(invocation -> {
            Set<Long> ids = invocation.getArgument(2);
            return instanceRows.stream().filter(row -> ids.contains(row.getResourceEntityId())).toList();
        });
        when(grants.selectAdmissionCandidatesByTypeOperations(eq(TENANT), anySet(), anyList()))
            .thenAnswer(invocation -> List.copyOf(admissionCandidates));
        when(grants.selectAdmissionParentsByIds(eq(TENANT), anySet())).thenAnswer(invocation -> List.copyOf(admissionParents));
        when(grants.selectValidByRoleIds(eq(TENANT), anySet())).thenAnswer(invocation -> {
            Set<Long> roleIds = invocation.getArgument(1);
            return listRows.stream().filter(row -> roleIds.contains(row.getAbstractRoleId())).toList();
        });
        ObjectMapper json = JsonMapper.builder().configureForJackson2().build();
        var conditions = new PermissionConditionDomainServiceImpl(conditionMapper, cache,
            CelConditionRuntime.create(CelRuntimeOptions.defaults()), ZoneOffset.UTC, mock(SubjectProfileSource.class));
        var conflicts = new PermissionConflictDomainServiceImpl(rules, cache, json, subjects);
        FactStore factStore = new FactStore(types, operations, resources, roleMapper, grants, resourceMapper, cache,
            new RolePermEntryMapper());
        kernel = new EngineKernel(limits,
            new ExecutionObserver(clock, metrics, new QueryAuditCollector()),
            new SubjectResolver(subjects, conflicts), factStore,
            new AssociationFilter(associations, factStore), new DomainConditionEvaluator(conditions), conflicts, true);
    }

    @Override
    public void close() {
        evidenceLog.close();
    }

    public EngineKernel kernel() {
        return kernel;
    }

    public EngineLimits limits() {
        return limits;
    }

    public QueryEngineMetrics metrics() {
        return metrics;
    }

    public DecisionExecutor decisions() {
        return new DecisionExecutor(kernel);
    }

    public ScopeAndResourceExecutor scopes() {
        return new ScopeAndResourceExecutor(kernel);
    }

    public AdmissionExecutor admissions() {
        return new AdmissionExecutor(kernel);
    }

    public List<String> evidenceLines() {
        return evidenceLog.linesStartingWith("CONFLICT_DETECTED");
    }

    // ===== 夹具 =====

    /** 清空预置操作目录；需要从零登记目录的用例在登记前调用。 */
    public void resetCatalog() {
        catalog.clear();
    }

    /** 从操作目录撤销一个操作定义（连同它的蕴含边）。 */
    public void removeOperation(long id) {
        catalog.remove(id);
    }

    /** 登记操作定义；impliedIds 为它直接覆盖的同类型操作 ID。 */
    public OperationPermission op(long id, int type, String code, Long... impliedIds) {
        return catalog.add(id, type, code, impliedIds);
    }

    /** 授权行夹具：角色 10，操作列存目录中（类型, 操作码）对应的操作 ID；entity 为空即整类授权。 */
    public RoleResourcePermission grant(long id, int type, Long entity, String operationCode) {
        RoleResourcePermission row = grant(id, ROLE);
        row.setResourceType(type);
        row.setResourceEntityId(entity);
        row.setOperationPermissionId(catalog.operationId(type, operationCode));
        row.setScopeAll(entity == null);
        return row;
    }

    /** 依赖父权限的子授权行（dependOn=parentId）。 */
    public RoleResourcePermission dependent(long id, Long entity, long parentId) {
        RoleResourcePermission row = grant(id, 1, entity, "VIEW");
        row.setDependOn(parentId);
        return row;
    }

    /** 整类授权行：REPORT:VIEW（操作 11）。 */
    public static RoleResourcePermission grant(long id, long role) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setId(id); row.setTenantId(TENANT); row.setAbstractRoleId(role); row.setResourceType(1);
        row.setOperationPermissionId(CatalogFixture.REPORT_VIEW); row.setScopeAll(true); row.setCanGrant(false);
        row.setGrantSource("MANUAL");
        return row;
    }

    /** 准入候选行夹具：角色 10，可转授、来源 MANUAL；entity 为空即整类授权。 */
    public static RoleResourcePermission admissionRow(long id, Long entity, long operationId) {
        RoleResourcePermission row = new RoleResourcePermission();
        row.setId(id); row.setTenantId(TENANT); row.setAbstractRoleId(ROLE); row.setResourceType(1);
        row.setResourceEntityId(entity); row.setOperationPermissionId(operationId);
        row.setScopeAll(entity == null); row.setCanGrant(true); row.setGrantSource("MANUAL");
        return row;
    }

    /** 登记一条权限互斥规则：REPORT 的 VIEW 与 UPDATE 互斥。 */
    public void mutex() {
        PermissionConflictRule rule = new PermissionConflictRule();
        rule.setId(90L); rule.setFirstOperationPermissionId(11L); rule.setSecondOperationPermissionId(12L);
        when(rules.selectByConflictType(TENANT, "PERM_MUTEX")).thenReturn(List.of(rule));
    }

    public static PermissionCondition condition(long id, boolean enabled, String expression) {
        PermissionCondition row = new PermissionCondition();
        row.setId(id); row.setTenantId(TENANT); row.setEnabled(enabled); row.setExpression(expression);
        row.setGatewayEvaluable(true);
        return row;
    }

    /** 一条通过（评估时刻的日期落在当天）的条件表达式；条件时区 UTC，评估时刻取 {@link #FIXED_CLOCK}。 */
    public static final String PASSING_CONDITION = "request.date == '2004-01-02'";

    /** 一条不通过（评估时刻 02:00 不在 09:00 之后）的条件表达式。 */
    public static final String FAILING_CONDITION = "request.hour >= 9";

    public static RolePermEntry entry(RoleResourcePermission row) {
        return new RolePermEntryMapper().toEntry(row);
    }
}
