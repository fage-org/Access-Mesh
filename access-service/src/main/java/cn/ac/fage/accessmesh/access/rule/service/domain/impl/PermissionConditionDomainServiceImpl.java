package cn.ac.fage.accessmesh.access.rule.service.domain.impl;

import cn.ac.fage.accessmesh.access.engine.core.BatchConditionEvaluator;
import cn.ac.fage.accessmesh.access.engine.core.SubjectProfileSource;
import cn.ac.fage.accessmesh.access.engine.kernel.ConditionEnvironment;
import cn.ac.fage.accessmesh.access.engine.kernel.ResourceContext;
import cn.ac.fage.accessmesh.access.engine.vo.RolePermEntry;
import cn.ac.fage.accessmesh.access.infrastructure.cache.AccessCacheCatalog;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.rule.entity.PermissionCondition;
import cn.ac.fage.accessmesh.access.rule.mapper.PermissionConditionMapper;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService;
import cn.ac.fage.accessmesh.access.rule.service.domain.PermissionConditionDomainService.ConditionRule;
import cn.ac.fage.accessmesh.common.cache.CacheReadToken;
import cn.ac.fage.accessmesh.common.cache.CacheService;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionException;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionRuntime;
import cn.ac.fage.accessmesh.perm.common.cel.CelConditionVariables;
import cn.ac.fage.accessmesh.perm.common.cel.CelEvaluationOutcome;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 权限条件领域服务实现（T-ACCESS-175）
 * <p>
 * 条件是 CEL 表达式：公共条件模板经 {@code CONDITION_RULES} 缓存读取，内联条件表达式随授权行；
 * 编译/规范化/求值全部走 perm-common 的共享 CEL 运行时，access-service 与 gateway 同源。
 * 求值一律 fail-close：条件缺失/禁用/编译失败、变量未绑定、畸形输入、求值异常都按不通过处理。
 * </p>
 */
@Service
public class PermissionConditionDomainServiceImpl implements PermissionConditionDomainService {

    private static final Logger log = LoggerFactory.getLogger(PermissionConditionDomainServiceImpl.class);

    private static final String SUBJECT_VARIABLE_PREFIX = "subject.";

    private final PermissionConditionMapper conditionMapper;
    private final CacheService cacheService;
    private final CelConditionRuntime celRuntime;
    /** 部署级条件时区（access.condition.timezone）：request.date/time/hour/dayOfWeek 的换算时区。 */
    private final ZoneId conditionZone;
    private final SubjectProfileSource subjectProfiles;

    /**
     * 构造函数注入依赖
     *
     * @param conditionMapper 条件数据访问层
     * @param cacheService    统一缓存服务
     * @param celRuntime      共享 CEL 运行时
     * @param conditionZone   部署级条件时区
     * @param subjectProfiles 主体画像读取端口（subject.* 绑定）
     */
    public PermissionConditionDomainServiceImpl(PermissionConditionMapper conditionMapper,
                                                CacheService cacheService,
                                                CelConditionRuntime celRuntime,
                                                ZoneId conditionZone,
                                                SubjectProfileSource subjectProfiles) {
        this.conditionMapper = conditionMapper;
        this.cacheService = cacheService;
        this.celRuntime = celRuntime;
        this.conditionZone = conditionZone;
        this.subjectProfiles = subjectProfiles;
    }

    @Override
    public CompiledCelCondition compileExpression(String expression) {
        try {
            return celRuntime.compile(expression);
        } catch (CelConditionException e) {
            throw new BizException(AccessErrorCode.CONDITION_RULES_INVALID.getCode(), e.getMessage());
        }
    }

    @Override
    public BatchConditionEvaluator openBatchEvaluator(Long tenantId) {
        return new BatchConditionEvaluatorImpl(tenantId);
    }

    /** 评估记忆键：同一表达式在不同资源上下文下结论可以不同，按（表达式, 资源上下文）记忆。 */
    private record EvaluationKey(String expression, ResourceContext resource) {
    }

    /**
     * 请求级批量条件评估器（T-PERM-061：公共条件四态快照 + 增量装载 + fail-close）。
     * <p>
     * 快照、编译记忆、评估记忆与主体画像都挂在 per-request 实例上——引擎经方法参数传递，禁止落单例字段。
     * </p>
     */
    private final class BatchConditionEvaluatorImpl implements BatchConditionEvaluator {

        private final Long tenantId;
        /** conditionId → 四态快照（含失败态——同 ID 请求内至多回源一次的显式记忆） */
        private final Map<Long, LoadedCondition> snapshot = new LinkedHashMap<>();
        /** 表达式文本 → 编译结果（含失败态；内联条件与公共条件共用） */
        private final Map<String, Optional<CompiledCelCondition>> compiledByText = new HashMap<>();
        /** （表达式, 资源上下文） → 评估结果记忆（主体与请求环境在一次执行内不变） */
        private final Map<EvaluationKey, Boolean> evaluated = new HashMap<>();
        /** 主体画像惰性加载：仅表达式引用 subject.* 时读取，一次执行至多一次 */
        private Optional<SubjectProfileSource.Profile> subjectProfile;
        /** 请求级共享读取起点：各阶段先后发现条件时共用，回填只写剩余 TTL */
        private CacheReadToken<ConditionRule> readToken;

        BatchConditionEvaluatorImpl(Long tenantId) {
            this.tenantId = tenantId;
        }

        @Override
        public void preload(Long tenantId, Set<Long> conditionIds) {
            if (conditionIds == null || conditionIds.isEmpty()) {
                return;
            }
            Set<Long> toLoad = new LinkedHashSet<>();
            for (Long id : conditionIds) {
                if (id != null && !snapshot.containsKey(id)) {
                    toLoad.add(id);
                }
            }
            if (toLoad.isEmpty()) {
                return;
            }
            // ① 批量读缓存（命中视为 OK——禁用/删除条件经写路径 evict）
            Map<Long, ConditionRule> cached = cacheService.getBatch(AccessCacheCatalog.CONDITION_RULES, tenantId, toLoad);
            Set<Long> miss = new LinkedHashSet<>();
            for (Long id : toLoad) {
                ConditionRule rule = cached.get(id);
                if (rule != null) {
                    snapshot.put(id, new LoadedCondition(LoadedCondition.STATUS_OK, rule.expression()));
                } else {
                    miss.add(id);
                }
            }
            if (miss.isEmpty()) {
                return;
            }
            // ② miss 批量回源：selectValidByIds 只滤租户+软删不滤 enabled——禁用/缺失/编译
            //    失败记请求级失败状态，仅 OK 入正缓存（朴素批量把禁用条件当有效规则入缓存
            //    = 权限绕过方向，T-PERM-061 设计定稿四态 fail-close）
            if (readToken == null) {
                readToken = cacheService.beginRead(AccessCacheCatalog.CONDITION_RULES);
            }
            List<PermissionCondition> rows = conditionMapper.selectValidByIds(tenantId, miss);
            Map<Long, PermissionCondition> rowById = new LinkedHashMap<>();
            for (PermissionCondition condition : rows) {
                rowById.put(condition.getId(), condition);
            }
            Map<Long, ConditionRule> toPut = new LinkedHashMap<>();
            for (Long id : miss) {
                PermissionCondition condition = rowById.get(id);
                if (condition == null) {
                    snapshot.put(id, new LoadedCondition(LoadedCondition.STATUS_NOT_FOUND, null));
                    continue;
                }
                if (!Boolean.TRUE.equals(condition.getEnabled())) {
                    snapshot.put(id, new LoadedCondition(LoadedCondition.STATUS_DISABLED, null));
                    continue;
                }
                // 落库前已编译通过；此处编译失败属存储损坏，按不可用处理且不入缓存
                if (compileQuietly(condition.getExpression()).isEmpty()) {
                    log.error("Failed to compile stored condition expression, conditionId: {}", id);
                    snapshot.put(id, new LoadedCondition(LoadedCondition.STATUS_INVALID, null));
                    continue;
                }
                snapshot.put(id, new LoadedCondition(LoadedCondition.STATUS_OK, condition.getExpression()));
                toPut.put(id, new ConditionRule(condition.getExpression(),
                    Boolean.TRUE.equals(condition.getGatewayEvaluable())));
            }
            // ③ 仅 OK 回填缓存（beginRead 剩余 TTL）
            if (!toPut.isEmpty()) {
                cacheService.putBatch(readToken, tenantId, toPut);
            }
        }

        @Override
        public List<RolePermEntry> evaluate(Long tenantId, List<RolePermEntry> entries,
                                            ConditionEnvironment environment) {
            // 防御兜底：引擎按阶段预载后此处零 IO（不新增批次）
            Set<Long> referenced = new LinkedHashSet<>();
            for (RolePermEntry entry : entries) {
                if (entry.hasCondition() && entry.conditionId() != null) {
                    referenced.add(entry.conditionId());
                }
            }
            preload(tenantId, referenced);
            List<RolePermEntry> passed = new ArrayList<>(entries.size());
            for (RolePermEntry entry : entries) {
                if (passes(entry, environment)) {
                    passed.add(entry);
                }
            }
            return passed;
        }

        @Override
        public RuleStatus ruleStatus(Long conditionId) {
            LoadedCondition loaded = snapshot.get(conditionId);
            if (loaded == null) {
                throw new IllegalStateException("条件状态必须在 preload 后读取");
            }
            RuleStatus status = RuleStatus.valueOf(loaded.status());
            if (status != RuleStatus.OK) {
                return status;
            }
            return compileQuietly(loaded.expression()).isPresent() ? RuleStatus.OK : RuleStatus.INVALID;
        }

        @Override
        public RuleStatus inlineStatus(String expression) {
            if (expression == null || expression.isBlank()) {
                return RuleStatus.INVALID;
            }
            return compileQuietly(expression).isPresent() ? RuleStatus.OK : RuleStatus.INVALID;
        }

        @Override
        public CompiledCelCondition compiledRule(Long conditionId) {
            LoadedCondition loaded = snapshot.get(conditionId);
            if (loaded == null) {
                throw new IllegalStateException("条件状态必须在 preload 后读取");
            }
            return LoadedCondition.STATUS_OK.equals(loaded.status())
                ? compileQuietly(loaded.expression()).orElse(null) : null;
        }

        @Override
        public CompiledCelCondition compiledInline(String expression) {
            if (expression == null || expression.isBlank()) {
                return null;
            }
            return compileQuietly(expression).orElse(null);
        }

        /**
         * 快照评估：无条件放行；条件不可用（缺失/禁用/编译失败/引用损坏）或求值失败一律不通过。
         * 是否带条件以公共/内联两列为准并与 hasCondition 标志取或——标志与列不一致属缓存/存储损坏，
         * 任一侧声称带条件都按带条件处理（不得因标志失真放行）。
         */
        private boolean passes(RolePermEntry entry, ConditionEnvironment environment) {
            if (!entry.hasCondition() && entry.conditionId() == null && entry.inlineCondition() == null) {
                return true;
            }
            CompiledCelCondition condition = availableCondition(entry);
            if (condition == null) {
                return false;
            }
            ResourceContext resource = environment == null ? null : environment.resource();
            return evaluated.computeIfAbsent(new EvaluationKey(condition.normalizedExpression(), resource),
                key -> evaluateOnce(condition, environment));
        }

        /** 条目引用的可用条件：公共条件取快照且须为 OK，内联条件取行上表达式并编译；不可用返回 null。 */
        private CompiledCelCondition availableCondition(RolePermEntry entry) {
            if (entry.conditionId() != null) {
                LoadedCondition loaded = snapshot.get(entry.conditionId());
                return loaded != null && LoadedCondition.STATUS_OK.equals(loaded.status())
                    ? compileQuietly(loaded.expression()).orElse(null) : null;
            }
            // hasCondition 但公共/内联两列皆空属引用损坏：fail-close
            return entry.inlineCondition() == null ? null : compileQuietly(entry.inlineCondition()).orElse(null);
        }

        private Optional<CompiledCelCondition> compileQuietly(String expression) {
            return compiledByText.computeIfAbsent(expression, text -> {
                try {
                    return Optional.of(celRuntime.compile(text));
                } catch (CelConditionException e) {
                    return Optional.empty();
                }
            });
        }

        private boolean evaluateOnce(CompiledCelCondition condition, ConditionEnvironment environment) {
            CelEvaluationOutcome outcome = celRuntime.evaluate(condition, variables(condition, environment));
            if (outcome.error().isPresent()) {
                log.debug("CEL condition evaluation failed, treated as not satisfied (tenantId={}, expression={}, resource={}): {}",
                    tenantId, condition.normalizedExpression(),
                    environment == null ? null : environment.resource(), outcome.error().get());
            }
            return outcome.passed();
        }

        /** CEL 变量绑定：request.* 按部署级条件时区换算；subject.* 仅表达式引用时读取主体画像；
         *  resource.* 取被访问资源，业务上下文绑定到 resource.attrs。 */
        private Map<String, Object> variables(CompiledCelCondition condition, ConditionEnvironment environment) {
            CelConditionVariables.Builder builder = CelConditionVariables.builder();
            if (environment == null || environment.evaluatedAt() == null) {
                return builder.build();
            }
            builder.request(environment.evaluatedAt().toInstant(ZoneOffset.UTC), conditionZone, environment.clientIp());
            if (environment.userId() != null
                && condition.referencedVariables().stream().anyMatch(name -> name.startsWith(SUBJECT_VARIABLE_PREFIX))) {
                subjectProfile(environment.userId()).ifPresent(profile -> builder.subject(environment.userId(),
                    profile.typeCode(), profile.externalId(), profile.attrs()));
            }
            if (environment.resource() != null) {
                builder.resource(environment.resource().typeCode(), environment.resource().code(),
                    environment.attributes());
            }
            return builder.build();
        }

        private Optional<SubjectProfileSource.Profile> subjectProfile(Long userId) {
            if (subjectProfile == null) {
                subjectProfile = subjectProfiles.load(tenantId, userId);
            }
            return subjectProfile;
        }
    }

    /** 公共条件加载结果（状态 + 表达式，非 OK 状态时表达式为 null；状态名与 RuleStatus 同名） */
    private record LoadedCondition(String status, String expression) {
        static final String STATUS_OK = "OK";
        static final String STATUS_DISABLED = "DISABLED";
        static final String STATUS_NOT_FOUND = "NOT_FOUND";
        static final String STATUS_INVALID = "INVALID";
    }

    // ===== Q-009 收敛读（T-ACCESS-044）：无缓存直读、不声明事务——供 grant 授权链路消费 =====

    @Override
    public List<PermissionCondition> selectValidConditionsByIds(Long tenantId, Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return conditionMapper.selectValidByIds(tenantId, ids);
    }

    @Override
    public List<PermissionCondition> selectValidConditionsByCodes(Long tenantId, Set<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        return conditionMapper.selectValidByCodes(tenantId, codes);
    }
}
