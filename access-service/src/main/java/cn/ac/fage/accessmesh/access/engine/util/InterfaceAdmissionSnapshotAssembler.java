package cn.ac.fage.accessmesh.access.engine.util;

import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.EngineLimits;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryBudgetExceededException;
import cn.ac.fage.accessmesh.access.engine.kernel.QueryExecutionException;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.enums.ResourceTypeCode;
import cn.ac.fage.accessmesh.access.type.mapper.OperationPermissionMapper;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.perm.common.admission.AdmissionRoutePatternException;
import cn.ac.fage.accessmesh.perm.common.admission.AdmissionRouteTable;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp.RouteEntry;
import cn.ac.fage.accessmesh.perm.common.cel.CompiledCelCondition;
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import tools.jackson.core.JacksonException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 操作准入快照装配器（T-ACCESS-059 / T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * 路由要求解析（操作行批量装载 + 类型值反查，一次批量）、路由表编译、候选投影（原始 GrantFact
 * 不去重合并，按 type-operation＋条件身份＋候选类别归并）与两层快照的最终组装。在线判定与快照构建
 * 共用这里的路由匹配与要求解析（本地投影与在线一致，N12）。
 * </p>
 * <p>
 * 快照自 T-ACCESS-181 起拆为两层：服务路由表（{@link InterfaceAdmissionRoutesResp}，与主体无关）与
 * 用户准入候选（{@link InterfaceAdmissionCandidatesResp}）。候选以显式 {@code conditionKind} 携带身份，
 * 快照顶层单源携带部署级条件时区 {@code conditionTimeZone}，网关按它分流并对可下发条件本地求值。
 * </p>
 */
@Component
public class InterfaceAdmissionSnapshotAssembler {

    private final OperationPermissionMapper operationPermissionMapper;
    private final TypeResolutionService typeResolutionService;
    private final ObjectMapper objectMapper;
    private final EngineLimits limits;
    private final ZoneId conditionTimeZone;

    public InterfaceAdmissionSnapshotAssembler(OperationPermissionMapper operationPermissionMapper,
                                               TypeResolutionService typeResolutionService,
                                               ObjectMapper objectMapper, EngineLimits limits,
                                               ZoneId conditionTimeZone) {
        this.operationPermissionMapper = operationPermissionMapper;
        this.typeResolutionService = typeResolutionService;
        this.objectMapper = objectMapper;
        this.limits = limits;
        this.conditionTimeZone = Objects.requireNonNull(conditionTimeZone, "conditionTimeZone");
    }

    /** 路由与解析后要求的配对。 */
    public record RouteRequirement(String httpMethod, String pathPattern, AdmissionRequirement requirement) {}

    /**
     * 批量解析映射集的准入要求：required_operation_id 悬空、操作行缺失/软删、
     * 所属类型不可反查均为配置故障 20071（不猜默认操作）；要求类型为 API 同样 20071
     * ——API 授权已随 T-ACCESS-062 全灭，API 类型操作作准入要求恒无候选（死配置，
     * 写侧共用保存入口已拒绝，此处兜底存量/直写脏数据，2026-09-28 拍板收窄）。
     */
    public List<RouteRequirement> resolveRouteRequirements(Long tenantId, List<ResourceApiMapping> mappings) {
        limits.snapshotRoutes(mappings.size());
        if (mappings.isEmpty()) {
            return List.of();
        }
        Set<Long> operationIds = mappings.stream()
            .map(ResourceApiMapping::getRequiredOperationId).collect(Collectors.toCollection(LinkedHashSet::new));
        if (operationIds.contains(null)) {
            throw configFault("启用映射缺业务操作引用（required_operation_id 悬空）");
        }
        Map<Long, OperationPermission> operationById = operationPermissionMapper.selectValidByIds(tenantId, operationIds)
            .stream().collect(Collectors.toMap(OperationPermission::getId, op -> op));
        Map<Integer, String> typeCodeByValue = reverseTypeValues(tenantId,
            operationById.values().stream().map(OperationPermission::getResourceType).collect(Collectors.toSet()));

        List<RouteRequirement> routes = new ArrayList<>(mappings.size());
        for (ResourceApiMapping mapping : mappings) {
            OperationPermission op = operationById.get(mapping.getRequiredOperationId());
            if (op == null || op.getCode() == null || op.getCode().isBlank()) {
                throw configFault("映射操作引用损坏: " + mapping.getHttpMethod() + " " + mapping.getPathPattern());
            }
            String typeCode = typeCodeByValue.get(op.getResourceType());
            if (typeCode == null) {
                throw configFault("映射操作引用的类型定义不可解析: " + mapping.getHttpMethod()
                    + " " + mapping.getPathPattern());
            }
            if (ResourceTypeCode.API.equals(typeCode)) {
                throw configFault("映射操作引用为 API 类型（API 仅用于接口登记，作准入要求恒无候选）: "
                    + mapping.getHttpMethod() + " " + mapping.getPathPattern());
            }
            routes.add(new RouteRequirement(mapping.getHttpMethod(), mapping.getPathPattern(),
                new AdmissionRequirement(typeCode, op.getCode())));
        }
        return routes;
    }

    /**
     * 在线判定的路由选取：按「方法＋规范化路径」从给定映射集取全部命中的路径模式，不解析要求——
     * 目录检查限于当前要求，与当前要求无关的映射损坏不牵连这次判定（契约 §25.4）。
     * 路径模式不是受支持的形态按配置故障 20071，不猜测其意图。
     */
    public Set<String> matchedRoutePatterns(List<ResourceApiMapping> mappings, String httpMethod, String normalizedPath) {
        List<AdmissionRouteTable.Route<String>> patterns = mappings.stream()
            .map(mapping -> new AdmissionRouteTable.Route<>(
                mapping.getHttpMethod(), mapping.getPathPattern(), mapping.getPathPattern()))
            .toList();
        try {
            return AdmissionRouteTable.compile(patterns).match(httpMethod, normalizedPath);
        } catch (AdmissionRoutePatternException unsupported) {
            throw configFault("映射路径模式不是精确路径或不以 /** 结尾: " + unsupported.pathPattern());
        }
    }

    /**
     * 校验并编译路由表快照：每条路由的路径模式都必须是受支持的形态，否则整份按配置故障 20071
     * 失败——不受支持的写法在网关侧要么无法编译、要么永远不命中，会把配置错误表现成终端 403/503。
     */
    public AdmissionRouteTable<AdmissionRequirement> compileRouteTable(List<RouteRequirement> routes) {
        List<RouteEntry> entries = routes.stream()
            .map(route -> new RouteEntry(route.httpMethod(), route.pathPattern(), route.requirement()))
            .toList();
        try {
            return AdmissionRouteTable.of(entries);
        } catch (AdmissionRoutePatternException unsupported) {
            throw configFault("映射路径模式不是精确路径或不以 /** 结尾: " + unsupported.pathPattern());
        }
    }

    /**
     * 候选投影：每个去重要求消费准入执行器收集的候选授权，按（条件身份｜无条件）× 候选类别归并。
     * <p>
     * 条件身份显式写入 {@code conditionKind}：公共条件或内联条件存在时不得输出无条件；内联条件
     * 可下发时按规范化文本去重，不可下发时（表达式不下发）在同要求同类别下合并为一条回源分支。
     * 条件文本只在表达式只引用 {@code request.*}（网关可本地求值）时下发，引用主体或资源变量的
     * 条件不带文本、由网关回源在线判定——可下发与否取表达式自身的静态分析结果。
     * 上下文子行恒不可本地评估，网关不做父运行时判定，业务必须传真实父上下文。
     * </p>
     *
     * @param candidatesByRequirement 准入要求 → 结构有效、条件可用的候选授权
     * @param conditions              候选的生效条件（授权行 ID → 编译结果），由准入执行器随候选给出
     */
    public List<OperationCandidateEntry> projectCandidates(Map<TypeOperation, List<GrantFact>> candidatesByRequirement,
                                                           Map<Long, CompiledCelCondition> conditions) {
        Map<MergeKey, OperationCandidateEntry> merged = new LinkedHashMap<>();
        candidatesByRequirement.forEach((requirement, candidates) -> {
            for (GrantFact fact : candidates) {
                OperationCandidateEntry entry = project(requirement, fact,
                    conditions == null ? null : conditions.get(fact.permissionId()));
                merged.putIfAbsent(new MergeKey(entry.resourceTypeCode(), entry.operationCode(),
                    entry.conditionKind(), conditionIdentity(entry), entry.candidateKind()), entry);
            }
        });
        return List.copyOf(merged.values());
    }

    private static OperationCandidateEntry project(TypeOperation requirement, GrantFact fact,
                                                  CompiledCelCondition condition) {
        String typeCode = requirement.resourceTypeCode();
        String operationCode = requirement.operationCode();
        GrantFact.AdmissionCandidateKind kind = fact.admissionCandidateKind();
        if (kind == GrantFact.AdmissionCandidateKind.CONTEXT_DEFERRED) {
            return new OperationCandidateEntry(typeCode, operationCode, null, false, kind.name(),
                OperationCandidateEntry.CONDITION_CONTEXT_DEFERRED, null);
        }
        // 任一侧声称带条件都按带条件处理：不得因标志或列单侧失真输出无条件分支
        boolean conditioned = Boolean.TRUE.equals(fact.hasCondition())
            || fact.conditionId() != null || fact.inlineCondition() != null;
        if (!conditioned) {
            return new OperationCandidateEntry(typeCode, operationCode, null, true, kind.name(),
                OperationCandidateEntry.CONDITION_UNCONDITIONAL, null);
        }
        String expression = pushableExpression(condition);
        if (fact.conditionId() != null) {
            return new OperationCandidateEntry(typeCode, operationCode, fact.conditionId(),
                expression != null, kind.name(), OperationCandidateEntry.CONDITION_MANAGED, expression);
        }
        return new OperationCandidateEntry(typeCode, operationCode, null, expression != null, kind.name(),
            OperationCandidateEntry.CONDITION_INLINE, expression);
    }

    /** 可下发的条件文本：表达式只引用 request.* 时给出规范化文本，否则为 null（网关回源在线判定）。 */
    private static String pushableExpression(CompiledCelCondition condition) {
        return condition != null && condition.gatewayEvaluable() ? condition.normalizedExpression() : null;
    }

    /** 同一条件身份内的归并细分：公共条件按条件 ID，内联条件按可下发规范化文本（不可下发合并为单条回源占位）；无条件与上下文子行不细分。 */
    private static String conditionIdentity(OperationCandidateEntry entry) {
        if (OperationCandidateEntry.CONDITION_MANAGED.equals(entry.conditionKind())) {
            return String.valueOf(entry.conditionId());
        }
        if (OperationCandidateEntry.CONDITION_INLINE.equals(entry.conditionKind())) {
            return entry.conditionExpression() == null ? "" : entry.conditionExpression();
        }
        return "";
    }

    /** 候选归并键：type-operation ＋ 条件身份（含细分）＋ 候选类别（契约总册 §25.2 归并口径）。 */
    private record MergeKey(String resourceTypeCode, String operationCode, String conditionKind,
                            String conditionIdentity, String candidateKind) {}

    /**
     * 组装服务路由表快照（时效由调用方给定；恒 OPERATION_ADMISSION）。路由条数与载荷字节越过
     * 快照容量边界按技术故障失败，不裁剪后返回成功。
     */
    public InterfaceAdmissionRoutesResp assembleRoutes(Long tenantId, String serviceCode, long configGeneration,
                                                       LocalDateTime generatedAt, LocalDateTime expiresAt,
                                                       List<RouteRequirement> routes) {
        limits.snapshotRoutes(routes.size());
        List<RouteEntry> routeEntries = routes.stream()
            .map(route -> new RouteEntry(route.httpMethod(), route.pathPattern(), route.requirement()))
            .toList();
        InterfaceAdmissionRoutesResp response = new InterfaceAdmissionRoutesResp(
            InterfaceAdmissionRoutesResp.CURRENT_SCHEMA_VERSION,
            tenantId,
            serviceCode,
            generatedAt,
            expiresAt,
            configGeneration,
            routeEntries,
            "OPERATION_ADMISSION");
        checkPayloadSize(response);
        return response;
    }

    /** 组装用户准入候选快照（时效由调用方给定；恒 OPERATION_ADMISSION＋finalCheckRequired）。 */
    public InterfaceAdmissionCandidatesResp assembleCandidates(Long tenantId, InterfaceAdmissionCandidatesReq req,
                                                               LocalDateTime generatedAt, LocalDateTime expiresAt,
                                                               List<OperationCandidateEntry> candidates) {
        InterfaceAdmissionCandidatesResp response = new InterfaceAdmissionCandidatesResp(
            InterfaceAdmissionCandidatesResp.CURRENT_SCHEMA_VERSION,
            tenantId,
            new InterfaceAdmissionCandidatesResp.Subject(req.subjectTypeCode(), req.subjectExternalId()),
            req.serviceCode(),
            generatedAt,
            expiresAt,
            candidates,
            "OPERATION_ADMISSION",
            true,
            conditionTimeZone.getId());
        checkPayloadSize(response);
        return response;
    }

    private void checkPayloadSize(Object response) {
        if (limits.maxSnapshotBytes() == 0) return;
        // 使用实际响应 ObjectMapper 计 UTF-8 字节；流式丢弃输出，不先分配完整 byte[]。
        try {
            objectMapper.writeValue(new OutputStream() {
                private long bytes;
                @Override public void write(int value) { limits.snapshotBytes(++bytes); }
                @Override public void write(byte[] value, int offset, int length) {
                    bytes += length;
                    limits.snapshotBytes(bytes);
                }
            }, response);
        } catch (JacksonException error) {
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof QueryBudgetExceededException budget) throw budget;
            }
            throw new QueryExecutionException("准入快照载荷计量失败", error);
        }
    }

    /** 类型值 → 类型码反查（一次批量；resource_type 字典）。 */
    private Map<Integer, String> reverseTypeValues(Long tenantId, Set<Integer> typeValues) {
        if (typeValues.isEmpty()) {
            return Map.of();
        }
        return typeResolutionService.batchResolveTypeCodes(tenantId, "resource_type", typeValues);
    }

    private BizException configFault(String message) {
        return new BizException(AccessErrorCode.ADMISSION_CONFIG_FAULT.getCode(), message);
    }
}
