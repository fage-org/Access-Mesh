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
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * 权限查询引擎装配：共享内核一个 Bean，三个执行器各自一个 Bean。
 * <p>
 * Clock 沿进程本地时钟语义（EPP 强制 UTC 后即 UTC）。上下文存在 {@link MeterRegistry}
 * （actuator 引入后常态）即接 {@link MicrometerQueryEngineMetrics}；无 registry 的裁剪上下文回退 no-op。
 * 条件求值当前对接既有 JSON 条件存储接口（{@link DomainConditionEvaluator}）；里程碑 2C 接入 CEL 时
 * 只替换 {@link ConditionEvaluator} 的实现 Bean。
 * </p>
 */
@Configuration
@EnableConfigurationProperties(EngineLimits.class)
public class EngineConfiguration {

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
