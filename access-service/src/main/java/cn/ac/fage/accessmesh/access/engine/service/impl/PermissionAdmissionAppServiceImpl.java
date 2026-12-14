package cn.ac.fage.accessmesh.access.engine.service.impl;

import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesRequest;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCandidatesResult;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckRequest;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionCheckResult;
import cn.ac.fage.accessmesh.access.engine.executor.AdmissionExecutor;
import cn.ac.fage.accessmesh.access.engine.kernel.CallerContext;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.access.engine.kernel.User;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler;
import cn.ac.fage.accessmesh.access.engine.util.InterfaceAdmissionSnapshotAssembler.RouteRequirement;
import cn.ac.fage.accessmesh.access.engine.service.PermissionAdmissionAppService;
import cn.ac.fage.accessmesh.access.infrastructure.AccessRequestContext;
import cn.ac.fage.accessmesh.access.infrastructure.CallerType;
import cn.ac.fage.accessmesh.access.infrastructure.enums.AccessErrorCode;
import cn.ac.fage.accessmesh.access.resource.entity.ResourceApiMapping;
import cn.ac.fage.accessmesh.access.resource.entity.ServiceConfig;
import cn.ac.fage.accessmesh.access.resource.mapper.ResourceApiMappingMapper;
import cn.ac.fage.accessmesh.access.resource.mapper.ServiceConfigMapper;
import cn.ac.fage.accessmesh.access.engine.core.TypeResolutionService;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionCandidatesReq;
import cn.ac.fage.accessmesh.perm.common.dto.req.InterfaceAdmissionRoutesReq;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.AdmissionRequirement;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionCandidatesResp.OperationCandidateEntry;
import cn.ac.fage.accessmesh.perm.common.dto.resp.InterfaceAdmissionRoutesResp;
import cn.ac.fage.accessmesh.perm.common.util.RequestPathUtil;
import cn.ac.fage.accessmesh.common.enums.GlobalErrorCode;
import cn.ac.fage.accessmesh.common.exception.BizException;
import cn.ac.fage.accessmesh.common.exception.SystemException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 操作准入应用服务实现（T-ACCESS-059 / T-ACCESS-181，契约总册 §25.2）。
 * <p>
 * 在线判定与两层快照构建共用路由匹配与要求解析（本地投影与在线一致，N12）：按「方法＋规范化路径」
 * 从完整启用路由集取全部命中，多匹配同要求去重、异要求 20070；引用悬空 20071。路由匹配经
 * {@code perm-common} 的共享路由表，与网关本地判定是同一份实现。
 * </p>
 * <p>
 * 两层快照各自带配置代次自一致校验（构建前后复读比对，变更即废弃重建）；代次复读走独立
 * {@code selectConfigGeneration} 语句且 flushCache=true 强制落库——仅独立语句不够：同语句同参数
 * 二次调用仍会命中 MyBatis SESSION 级一级缓存，自一致比对恒相等。代次稳定后另有终校验（独立
 * {@code selectAuthState} 语句复读启停）：入口校验与首次代次读之间停用不改变代次比对结果，
 * 须在返回前确认服务状态仍适用。候选随服务路由的要求集合投影，路由变更同样使候选陈旧，
 * 所以候选构建也做代次自一致校验。
 * </p>
 */
@Service
public class PermissionAdmissionAppServiceImpl implements PermissionAdmissionAppService {

    private static final Logger log = LoggerFactory.getLogger(PermissionAdmissionAppServiceImpl.class);

    /** 构建重试上限：持续并发变更按技术故障失败关闭（不无限重试）。 */
    private static final int MAX_BUILD_ATTEMPTS = 3;

    /**
     * 快照建议有效期（{@link PermissionAdmissionAppService#SNAPSHOT_TTL}，T-ACCESS-060 边界
     * 推导与启动校验方程见常量注释）。
     */
    private static final Duration SNAPSHOT_TTL = PermissionAdmissionAppService.SNAPSHOT_TTL;

    private final AdmissionExecutor admissions;
    private final TypeResolutionService typeResolutionService;
    private final ResourceApiMappingMapper apiMappingMapper;
    private final ServiceConfigMapper serviceConfigMapper;
    private final InterfaceAdmissionSnapshotAssembler snapshotAssembler;

    public PermissionAdmissionAppServiceImpl(AdmissionExecutor admissions,
                                             TypeResolutionService typeResolutionService,
                                             ResourceApiMappingMapper apiMappingMapper,
                                             ServiceConfigMapper serviceConfigMapper,
                                             InterfaceAdmissionSnapshotAssembler snapshotAssembler) {
        this.admissions = admissions;
        this.typeResolutionService = typeResolutionService;
        this.apiMappingMapper = apiMappingMapper;
        this.serviceConfigMapper = serviceConfigMapper;
        this.snapshotAssembler = snapshotAssembler;
    }

    @Override
    @Transactional(readOnly = true)
    public InterfaceAdmissionResp interfaceAdmission(Long tenantId, InterfaceAdmissionReq req) {
        requireOwnedService(tenantId, req.serviceCode());
        if (!isEnabled(serviceConfigMapper.selectByTenantAndServiceCode(tenantId, req.serviceCode()))) {
            // 未登记/停用＝该服务无参与授权的路由（沿 check-interface 无注册拒绝口径）
            return InterfaceAdmissionResp.notRegistered();
        }
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());
        if (userId == null) return InterfaceAdmissionResp.userNotFound();

        List<ResourceApiMapping> mappings = apiMappingMapper.selectForInterfaceCheck(
            tenantId, req.serviceCode(), req.httpMethod());
        // 与网关本地判定同一口径：先规范化再匹配，矩阵参数与尾斜杠写法不会落到较弱的通配路由上。
        // 无法规范化的请求路径没有可匹配的路由，按无注册拒绝（网关入口已拒绝这类路径，此处兜底直连调用）
        Set<String> matchedPatterns;
        try {
            matchedPatterns = snapshotAssembler.matchedRoutePatterns(mappings, req.httpMethod(),
                RequestPathUtil.normalizedPath(req.path()));
        } catch (IllegalArgumentException invalidPath) {
            return InterfaceAdmissionResp.notRegistered();
        }
        List<ResourceApiMapping> matched = mappings.stream()
            .filter(mapping -> matchedPatterns.contains(mapping.getPathPattern())).toList();
        if (matched.isEmpty()) return InterfaceAdmissionResp.notRegistered();

        List<RouteRequirement> resolved = snapshotAssembler.resolveRouteRequirements(tenantId, matched);
        LinkedHashSet<AdmissionRequirement> requirements = new LinkedHashSet<>();
        for (RouteRequirement route : resolved) {
            requirements.add(route.requirement());
        }
        if (requirements.size() > 1) {
            throw new BizException(AccessErrorCode.ADMISSION_REQUIREMENT_AMBIGUOUS.getCode(),
                "多条启用路由对同一路径要求不同: " + req.httpMethod() + " " + req.path() + " -> " + requirements);
        }
        AdmissionRequirement requirement = requirements.iterator().next();

        AdmissionCheckResult admission = admissions.checkAdmission(new AdmissionCheckRequest(tenantId, new User(userId),
            CallerContext.fromCallerMap(req.context()),
            new TypeOperation(requirement.resourceTypeCode(), requirement.operationCode())));
        return admission.mayEnter()
            ? InterfaceAdmissionResp.mayEnter(requirement)
            : InterfaceAdmissionResp.deny(admission.reason().name(), requirement);
    }

    @Override
    @Transactional(readOnly = true)
    public InterfaceAdmissionRoutesResp interfaceAdmissionRoutes(Long tenantId, InterfaceAdmissionRoutesReq req) {
        requireOwnedService(tenantId, req.serviceCode());
        ServiceConfig config = serviceConfigMapper.selectByTenantAndServiceCode(tenantId, req.serviceCode());
        if (!isEnabled(config)) {
            // 未登记/停用＝该服务无参与授权的路由：空路由表成功快照，网关本地无命中按
            // 无注册匹配拒绝（DENY→403），与在线端点 notRegistered 语义对称（2026-09-28
            // 外评拍板：20071 仅保留给引用损坏等配置故障——停用是例行管理操作，
            // 抛 20071 会使网关对该服务全量 503 重试风暴）
            return emptyRoutes(tenantId, req.serviceCode(), config == null ? 0L : config.getConfigGeneration());
        }

        for (int attempt = 1; attempt <= MAX_BUILD_ATTEMPTS; attempt++) {
            long generationBefore = readGeneration(tenantId, req.serviceCode());
            List<RouteRequirement> routes = snapshotAssembler.resolveRouteRequirements(tenantId,
                apiMappingMapper.selectEnabledByServiceCode(tenantId, req.serviceCode()));
            // 路径模式不是受支持的形态属配置故障：整份路由表失败，不发布带死路由的部分快照
            snapshotAssembler.compileRouteTable(routes);
            long generationAfter = readGeneration(tenantId, req.serviceCode());
            if (generationAfter != generationBefore) {
                // 构建期配置代次改变：废弃本份结果重建（拍板限定语义：自一致校验，非跨节点强一致）
                log.info("Admission route snapshot build discarded on config generation change (tenant={}, service={}, {} -> {})",
                    tenantId, req.serviceCode(), generationBefore, generationAfter);
                continue;
            }
            // 终校验（代次保护的完备面）：代次比对只覆盖首次代次读之后的变更，入口校验与
            // 首次代次读之间停用会使代次前后一致但状态已变——强制落库复读确认
            // 仍在启用，把配置校验纳入每次构建的保护范围。服务行已不存在时代次读不到（-1），
            // 空路由表按未登记语义与入口分支一致取 0
            ServiceConfig authState = serviceConfigMapper.selectAuthState(tenantId, req.serviceCode());
            if (!isEnabled(authState)) {
                log.info("Admission route snapshot build hit disabled/unregistered service at final check (tenant={}, service={})",
                    tenantId, req.serviceCode());
                return emptyRoutes(tenantId, req.serviceCode(), authState == null ? 0L : generationAfter);
            }
            LocalDateTime generatedAt = LocalDateTime.now();
            return snapshotAssembler.assembleRoutes(tenantId, req.serviceCode(), generationAfter, generatedAt,
                generatedAt.plus(SNAPSHOT_TTL), routes);
        }
        throw new SystemException(GlobalErrorCode.SYSTEM_ERROR.code(),
            "准入路由表构建期间配置持续变更（重试 " + MAX_BUILD_ATTEMPTS + " 次后代次仍不稳定）: " + req.serviceCode());
    }

    @Override
    @Transactional(readOnly = true)
    public InterfaceAdmissionCandidatesResp interfaceAdmissionCandidates(Long tenantId, InterfaceAdmissionCandidatesReq req) {
        requireOwnedService(tenantId, req.serviceCode());
        ServiceConfig config = serviceConfigMapper.selectByTenantAndServiceCode(tenantId, req.serviceCode());
        if (!isEnabled(config)) {
            return emptyCandidates(tenantId, req);
        }
        Long userId = typeResolutionService.resolveUserId(tenantId, req.subjectTypeCode(), req.subjectExternalId());

        for (int attempt = 1; attempt <= MAX_BUILD_ATTEMPTS; attempt++) {
            long generationBefore = readGeneration(tenantId, req.serviceCode());
            List<RouteRequirement> routes = snapshotAssembler.resolveRouteRequirements(tenantId,
                apiMappingMapper.selectEnabledByServiceCode(tenantId, req.serviceCode()));

            List<OperationCandidateEntry> candidates = List.of();
            if (userId != null && !routes.isEmpty()) {
                candidates = buildCandidates(tenantId, userId, routes);
            }
            long generationAfter = readGeneration(tenantId, req.serviceCode());
            if (generationAfter != generationBefore) {
                // 路由要求集合变了，按它投影的候选随之作废：废弃本份结果重建
                log.info("Admission candidate snapshot build discarded on config generation change (tenant={}, service={}, {} -> {})",
                    tenantId, req.serviceCode(), generationBefore, generationAfter);
                continue;
            }
            ServiceConfig authState = serviceConfigMapper.selectAuthState(tenantId, req.serviceCode());
            if (!isEnabled(authState)) {
                log.info("Admission candidate snapshot build hit disabled/unregistered service at final check (tenant={}, service={})",
                    tenantId, req.serviceCode());
                return emptyCandidates(tenantId, req);
            }
            LocalDateTime generatedAt = LocalDateTime.now();
            return snapshotAssembler.assembleCandidates(tenantId, req, generatedAt,
                generatedAt.plus(SNAPSHOT_TTL), candidates);
        }
        throw new SystemException(GlobalErrorCode.SYSTEM_ERROR.code(),
            "准入候选快照构建期间配置持续变更（重试 " + MAX_BUILD_ATTEMPTS + " 次后代次仍不稳定）: " + req.serviceCode());
    }

    /** 候选构建：全部去重要求一次候选收集（同批要求共享读算，保持路由出现顺序）。 */
    private List<OperationCandidateEntry> buildCandidates(Long tenantId, Long userId, List<RouteRequirement> routes) {
        Set<TypeOperation> requirements = new LinkedHashSet<>();
        for (RouteRequirement route : routes) {
            requirements.add(new TypeOperation(route.requirement().resourceTypeCode(),
                route.requirement().operationCode()));
        }
        AdmissionCandidatesResult result = admissions.collectCandidates(
            new AdmissionCandidatesRequest(tenantId, new User(userId), requirements));
        return snapshotAssembler.projectCandidates(result.candidates(), result.conditions());
    }

    /** 空路由表快照（未登记/停用服务）：无参与授权的路由，网关本地恒无命中→DENY。 */
    private InterfaceAdmissionRoutesResp emptyRoutes(Long tenantId, String serviceCode, long generation) {
        LocalDateTime generatedAt = LocalDateTime.now();
        return snapshotAssembler.assembleRoutes(tenantId, serviceCode, generation, generatedAt,
            generatedAt.plus(SNAPSHOT_TTL), List.of());
    }

    /** 空候选快照（未登记/停用服务或主体未知）：无通过分支，网关本地恒 DENY。 */
    private InterfaceAdmissionCandidatesResp emptyCandidates(Long tenantId, InterfaceAdmissionCandidatesReq req) {
        LocalDateTime generatedAt = LocalDateTime.now();
        return snapshotAssembler.assembleCandidates(tenantId, req, generatedAt, generatedAt.plus(SNAPSHOT_TTL), List.of());
    }

    private static boolean isEnabled(ServiceConfig config) {
        return config != null && config.getStatus() != null && config.getStatus() == 1;
    }

    /**
     * 复读配置代次：独立语句 + flushCache=true 强制清本会话一级缓存后落库
     * （同语句二次调用走 SESSION 缓存会恒命中首次结果，自一致校验失效——外评修正）。
     */
    private long readGeneration(Long tenantId, String serviceCode) {
        Long generation = serviceConfigMapper.selectConfigGeneration(tenantId, serviceCode);
        return generation == null ? -1L : generation;
    }

    /**
     * 凭证身份服务归属约束（沿 sync-v2 先例）：per-service 凭证的 tenant/service 由认证链派生，
     * 请求 serviceCode 必须等于凭证所属服务；网关内部密钥形态（无 X-Service-Code 自报头，
     * 绑定 serviceCode=null）不受限——沿 check-interface 既有平台信任域口径。
     */
    private void requireOwnedService(Long tenantId, String serviceCode) {
        if (AccessRequestContext.getCallerType() == CallerType.SERVICE
            && AccessRequestContext.getServiceCode() != null
            && (!Objects.equals(tenantId, AccessRequestContext.getTenantId())
                || !Objects.equals(serviceCode, AccessRequestContext.getServiceCode()))) {
            throw new SecurityException("Service identity does not own requested service");
        }
    }
}
