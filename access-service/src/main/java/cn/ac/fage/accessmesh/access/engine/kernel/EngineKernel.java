package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConflictDomainService;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.function.Function;

/**
 * 共享内核的入口（重构方案 §3.1）：三个执行器共用的运行态生命周期与组件装配。
 * <p>
 * 每次调用打开一个 {@link RunContext}（结构校验零权限 I/O；固定评估时刻；调用方上下文边界先于
 * 任何权限读取检查），完成主体解析后把运行态交给执行器的执行体。运行中的技术故障统一包装为
 * {@link QueryExecutionException}（不当成拒绝、空清单或半批结果返回）；结构错误与已分类的
 * 配置故障保留具体类型。执行结束时无论成败都输出冲突证据、观测摘要与终态指标，然后释放运行态。
 * </p>
 * <p>
 * 组件职责：{@link SubjectResolver} 主体与角色互斥、{@link OperationCatalog} 操作目录与传递闭包、
 * {@link FactStore} 全部数据读取与请求内去重、{@link PolicyEvaluator} 条件与权限互斥、
 * {@link AssociationFilter} 资源关系过滤、{@link ExecutionObserver} 时钟与观测。
 * </p>
 */
public final class EngineKernel {
    private final EngineLimits limits;
    private final ExecutionObserver observer;
    private final SubjectResolver subjects;
    private final FactStore facts;
    private final AssociationFilter associations;
    private final ConditionEvaluator conditions;
    private final PermissionConflictDomainService conflicts;
    private final boolean candidateIndexEnabled;

    public EngineKernel(EngineLimits limits, ExecutionObserver observer, SubjectResolver subjects,
                        FactStore facts, AssociationFilter associations, ConditionEvaluator conditions,
                        PermissionConflictDomainService conflicts, boolean candidateIndexEnabled) {
        this.limits = Objects.requireNonNull(limits);
        this.observer = Objects.requireNonNull(observer);
        this.subjects = Objects.requireNonNull(subjects);
        this.facts = Objects.requireNonNull(facts);
        this.associations = Objects.requireNonNull(associations);
        this.conditions = Objects.requireNonNull(conditions);
        this.conflicts = Objects.requireNonNull(conflicts);
        this.candidateIndexEnabled = candidateIndexEnabled;
    }

    public FactStore facts() {
        return facts;
    }

    public AssociationFilter associations() {
        return associations;
    }

    /** 大批量候选选择是否允许建索引（配置项 {@code accessmesh.query.candidate-index-enabled}）。 */
    public boolean candidateIndexEnabled() {
        return candidateIndexEnabled;
    }

    /** 服务端当前时刻：空输入的调用不打开运行态，直接用它组装空结果。 */
    public LocalDateTime timestamp() {
        return observer.now();
    }

    /**
     * 执行一次查询：结构校验 → 运行态 → 调用方上下文边界 → 主体解析 → 执行体。
     *
     * @param tenantId 可信租户上下文 ID，正数
     * @param subject  评估主体
     * @param caller   可信调用上下文
     * @param body     执行体，返回该次执行的结果
     */
    public <T> T execute(long tenantId, Subject subject, CallerContext caller, Function<RunContext, T> body) {
        validate(tenantId, subject, caller);
        RunContext run = new RunContext(tenantId, subject, caller, observer, limits.openBudget(System::nanoTime));
        // 执行耗时观测：从真实执行起点（结构校验之后）计时
        long startedNanos = System.nanoTime();
        run.bindFactories(
            () -> new PolicyEvaluator(run, conditions, conflicts, facts.entries(), facts),
            () -> new DecisionCore(run, facts));
        try {
            run.budget().inputContext(caller);
            subjects.resolve(run);
            run.budget().checkpoint();
            T result = body.apply(run);
            run.budget().checkpoint();
            return result;
        } catch (RuntimeException error) {
            run.recordExecutionFailure(error);
            throw technicalFailure(error);
        } finally {
            observer.completed(run, startedNanos);
            run.release();
        }
    }

    /** 运行中技术故障统一包装；结构错误及已分类的配置故障保留具体类型。 */
    private static RuntimeException technicalFailure(RuntimeException error) {
        if (error instanceof QueryValidationException || error instanceof QueryExecutionException) {
            return error;
        }
        return new QueryExecutionException("权限查询执行技术故障: " + error.getMessage(), error);
    }

    /** 结构错误零权限 I/O 拒绝（可供执行器在空输入短路前复核请求头）。 */
    public static void validate(long tenantId, Subject subject, CallerContext caller) {
        if (tenantId <= 0) {
            throw new QueryValidationException("tenantId 必须为正数: " + tenantId);
        }
        if (subject == null) {
            throw new QueryValidationException("subject 不能为空");
        }
        if (subject instanceof User user && user.userId() <= 0) {
            throw new QueryValidationException("User.userId 必须为正数: " + user.userId());
        }
        if (subject instanceof Roles roles) {
            for (Long roleId : roles.roleIds()) {
                if (roleId <= 0) {
                    throw new QueryValidationException("Roles.roleIds 必须全为正数: " + roleId);
                }
            }
        }
        if (caller == null) {
            throw new QueryValidationException("context 不能为空");
        }
    }
}
