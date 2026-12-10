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
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionSnapshotReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionSnapshotResp.RouteEntry;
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
 * 操作准入快照装配器（T-ACCESS-059，契约总册 §25.2 / 设计 §8.4）。
 * <p>
 * 路由要求解析（操作行批量装载 + 类型值反查，一次批量）、候选投影（原始 GrantFact
 * 不去重合并，按 type-operation＋条件身份＋候选类别归并）与最终组装。条件身份四态：
 * 无条件、公共条件（conditionId）、内联条件（可下发按规范化文本去重，不可下发按回源占位归并）、
 * 上下文子行；候选以显式 {@code conditionKind} 携带身份，快照顶层单源携带部署级条件时区
 * {@code conditionTimeZone}，网关按它分流并对可下发条件本地求值。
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

    /** 组装最终快照（模式/代次/时效字段由调用方给定；恒 OPERATION_ADMISSION＋finalCheckRequired）。 */
    public InterfaceAdmissionSnapshotResp assemble(Long tenantId, InterfaceAdmissionSnapshotReq req,
                                                   long configGeneration, LocalDateTime generatedAt,
                                                   LocalDateTime expiresAt, List<RouteRequirement> routes,
                                                   List<OperationCandidateEntry> candidates) {
        limits.snapshotRoutes(routes.size());
        List<RouteEntry> routeEntries = routes.stream()
            .map(route -> new RouteEntry(route.httpMethod(), route.pathPattern(), route.requirement()))
            .toList();
        InterfaceAdmissionSnapshotResp response = new InterfaceAdmissionSnapshotResp(
            InterfaceAdmissionSnapshotResp.CURRENT_SCHEMA_VERSION,
            tenantId,
            new InterfaceAdmissionSnapshotResp.Subject(req.subjectTypeCode(), req.subjectExternalId()),
            req.serviceCode(),
            generatedAt,
            expiresAt,
            configGeneration,
            routeEntries,
            candidates,
            "OPERATION_ADMISSION",
            true,
            conditionTimeZone.getId());
        checkPayloadSize(response);
        return response;
    }

    private void checkPayloadSize(InterfaceAdmissionSnapshotResp response) {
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
