package cn.ac.fage.accessmesh.access.engine;

import cn.ac.fage.accessmesh.access.engine.core.SubjectDomainService;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.DecisionExecutor;
import cn.ac.fage.accessmesh.access.engine.executor.ScopeAndResourceExecutor;
import cn.ac.fage.accessmesh.access.engine.kernel.AssociationFilter;
import cn.ac.fage.accessmesh.access.engine.kernel.ConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.DomainConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineKernel;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.ExecutionObserver;
import cn.ac.fage.accessmesh.access.engine.kernel.FactStore;
import cn.ac.fage.accessmesh.access.engine.kernel.MicrometerQueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryAuditCollector;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryEngineMetrics;
import cn.ac.fage.accessmesh.access.engine.kernel.SubjectResolver;
import cn.ac.fage.accessmesh.access.engine.util.RolePermEntryMapper;
import cn.ac.fage.accessmesh.access.grant.mapper.RoleResourcePermissionMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceEntityMapper;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceAssociationDomainService;
import cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService;
import cn.ac.fage.accessmesh.access.role.mapper.AbstractRoleMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionVariables;
import cn.ac.fage.accessmesh.perm.common.cel.CelRuntimeOptions;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 权限查询引擎装配：共享内核一个 Bean，三个执行器各自一个 Bean。
 * <p>
 * Clock 沿进程本地时钟语义（EPP 强制 UTC 后即 UTC）。上下文存在 {@link MeterRegistry}
 * （actuator 引入后常态）即接 {@link MicrometerQueryEngineMetrics}；无 registry 的裁剪上下文回退 no-op。
 * 条件求值对接共享 CEL 运行时（T-ACCESS-175）：{@link CelConditionRuntime} 与 gateway 同源，
 * 编译/规范化/求值只有这一份实现；{@code request.date/time/hour/dayOfWeek} 按部署级条件时区换算。
 * </p>
 */
@Configuration
@EnableConfigurationProperties(EngineLimits.class)
public class EngineConfiguration {

    /**
     * 部署级单一条件时区（{@code access.condition.timezone}）：条件里日期/时间/星期变量的换算时区，
     * 不做多租户时区；未配置取 UTC，非法时区名启动失败。
     */
    @Bean
    public ZoneId conditionTimeZone(@Value("${access.condition.timezone:UTC}") String configured) {
        return CelConditionVariables.resolveZone(configured);
    }

    /** 共享 CEL 条件运行时：表达式长度/AST 节点数上限与编译缓存取默认值（4096 码点 / 1000 节点 / 4096 条）。 */
    @Bean
    public CelConditionRuntime celConditionRuntime() {
        return CelConditionRuntime.create(CelRuntimeOptions.defaults());
    }

    @Bean
    public ConditionEvaluator conditionEvaluator(PermissionConditionDomainService conditions) {
        return new DomainConditionEvaluator(conditions);
    }

    @Bean
    public EngineKernel engineKernel(
            TypeResolutionService typeResolutionService,
            OperationPermissionDomainService operationPermissionDomainService,
            ResourceEntityDomainService resourceEntityDomainService,
            ResourceAssociationDomainService resourceAssociationDomainService,
            AbstractRoleMapper abstractRoleMapper,
            RoleResourcePermissionMapper roleResourcePermissionMapper,
            ResourceEntityMapper resourceEntityMapper,
            CacheService cacheService,
            RolePermEntryMapper rolePermEntryMapper,
            SubjectDomainService subjectDomainService,
            ConditionEvaluator conditionEvaluator,
            PermissionConflictDomainService permissionConflictDomainService,
            ObjectProvider<MeterRegistry> meterRegistry,
            @Value("${accessmesh.query.candidate-index-enabled:true}") boolean candidateIndexEnabled,
            EngineLimits limits) {
        MeterRegistry registry = meterRegistry.getIfAvailable();
        QueryEngineMetrics metrics = registry == null
            ? QueryEngineMetrics.noop()
            : new MicrometerQueryEngineMetrics(registry);
        FactStore factStore = new FactStore(typeResolutionService, operationPermissionDomainService,
            resourceEntityDomainService, abstractRoleMapper, roleResourcePermissionMapper, resourceEntityMapper,
            cacheService, rolePermEntryMapper);
        return new EngineKernel(limits,
            new ExecutionObserver(Clock.systemDefaultZone(), metrics, new QueryAuditCollector()),
            new SubjectResolver(subjectDomainService, permissionConflictDomainService), factStore,
            new AssociationFilter(resourceAssociationDomainService, factStore), conditionEvaluator,
            permissionConflictDomainService, candidateIndexEnabled);
    }

    @Bean
    public DecisionExecutor decisionExecutor(EngineKernel kernel) {
        return new DecisionExecutor(kernel);
    }

    @Bean
    public ScopeAndResourceExecutor scopeAndResourceExecutor(EngineKernel kernel) {
        return new ScopeAndResourceExecutor(kernel);
    }

    @Bean
    public AdmissionExecutor admissionExecutor(EngineKernel kernel) {
        return new AdmissionExecutor(kernel);
    }
}
