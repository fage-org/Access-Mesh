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
import cn.ac.fage.accessmesh.common.exception.BizException;
import tools.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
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
 * 不去重合并，按 type-operation＋条件身份＋候选类别归并）与最终组装。条件身份三态：
 * 无条件、公共条件（conditionId）、内联条件（授权行自带 CEL 表达式）。网关本地 CEL
 * 求值器随 T-ACCESS-176 落地，此前带条件候选一律标不可本地评估、不下发规则文本，
 * 由网关回源在线判定（不转为无条件）。
 * </p>
 */
@Component
public class InterfaceAdmissionSnapshotAssembler {

    private final OperationPermissionMapper operationPermissionMapper;
    private final TypeResolutionService typeResolutionService;
    private final ObjectMapper objectMapper;
    private final EngineLimits limits;

    public InterfaceAdmissionSnapshotAssembler(OperationPermissionMapper operationPermissionMapper,
                                               TypeResolutionService typeResolutionService,
                                               ObjectMapper objectMapper, EngineLimits limits) {
        this.operationPermissionMapper = operationPermissionMapper;
        this.typeResolutionService = typeResolutionService;
        this.objectMapper = objectMapper;
        this.limits = limits;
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
     * 只有无条件主授权候选 gatewayEvaluable=true；公共条件、内联条件与 CONTEXT_DEFERRED 分支
     * 恒 false、不下发规则文本——网关按「conditionId 为空且 gatewayEvaluable」识别无条件分支，
     * 其余一律回源在线判定（内联条件的 conditionId 同样为空，网关不得再以 conditionId 判定
     * 无条件放行）。CONTEXT_DEFERRED 分支网关不做父运行时判定，业务必须传真实父上下文。
     * </p>
     */
    public List<OperationCandidateEntry> projectCandidates(Long tenantId,
                                                           Map<TypeOperation, List<GrantFact>> candidatesByRequirement) {
        // 归并键：type-operation + 条件身份 + 候选类别（设计 §8.4 归并口径）；过渡期 DTO 不携带内联表达式文本，
        // 同要求+同候选类别的内联条件统一按 "I" 归并，避免快照响应输出多条完全相同的 JSON 条目
        Map<String, OperationCandidateEntry> merged = new LinkedHashMap<>();
        candidatesByRequirement.forEach((requirement, candidates) -> {
            for (GrantFact fact : candidates) {
                GrantFact.AdmissionCandidateKind kind = fact.admissionCandidateKind();
                boolean hasCondition = fact.hasCondition();
                merged.putIfAbsent(requirement.resourceTypeCode() + ":" + requirement.operationCode()
                        + "|" + conditionIdentity(fact) + "|" + kind,
                    new OperationCandidateEntry(
                        requirement.resourceTypeCode(),
                        requirement.operationCode(),
                        fact.conditionId(),
                        !hasCondition && kind != GrantFact.AdmissionCandidateKind.CONTEXT_DEFERRED,
                        kind.name(),
                        null));
            }
        });
        return List.copyOf(merged.values());
    }

    /** 条件归并身份："-"=无条件；"C:id"=公共条件；"I"=内联条件（T-ACCESS-175 过渡期不携表达式，T-ACCESS-176 再细分）。 */
    private static String conditionIdentity(GrantFact fact) {
        if (fact.conditionId() != null) return "C:" + fact.conditionId();
        return fact.inlineCondition() == null ? "-" : "I";
    }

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
            true);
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
