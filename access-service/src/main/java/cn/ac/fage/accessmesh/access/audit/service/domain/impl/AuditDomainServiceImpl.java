package cn.ac.fage.accessmesh.access.audit.service.domain.impl;

import cn.ac.fage.accessmesh.access.audit.entity.OperationLog;
import cn.ac.fage.accessmesh.access.audit.entity.PermissionChangeLog;
import cn.ac.fage.accessmesh.access.audit.mapper.OperationLogMapper;
import cn.ac.fage.accessmesh.access.audit.mapper.PermissionChangeLogMapper;
import cn.ac.fage.accessmesh.access.audit.service.domain.AuditDomainService;
import cn.ac.fage.accessmesh.access.audit.util.JsonValidationUtils;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 审计领域服务实现类
 * <p>
 * 合并 PermissionChangeDomainServiceImpl 和 OperationLogDomainServiceImpl 两个旧实现。
 * 提供权限变更日志记录、操作日志异步记录、变更历史查询等审计功能。
 * 操作日志使用@Async注解异步写入，不阻塞主业务流程。
 * 变更日志使用批量插入优化写入性能。
 * </p>
 */
@Service
public class AuditDomainServiceImpl implements AuditDomainService {

    private final PermissionChangeLogMapper changeLogMapper;
    private final OperationLogMapper operationLogMapper;

    /**
     * 构造函数注入依赖
     *
     * @param changeLogMapper      权限变更日志数据访问层
     * @param operationLogMapper   操作日志数据访问层
     */
    public AuditDomainServiceImpl(PermissionChangeLogMapper changeLogMapper,
                                   OperationLogMapper operationLogMapper) {
        this.changeLogMapper = changeLogMapper;
        this.operationLogMapper = operationLogMapper;
    }

    // ===== 变更日志记录 =====

    /**
     * 批量记录权限变更日志
     * <p>
     * 将多个变更操作批量记录到权限变更日志表。
     * 使用批量插入优化，避免逐条插入的性能问题。
     * </p>
     *
     * @param context 变更上下文
     * @param changes 变更条目列表
     */
    @Override
    public void recordChangeLog(ChangeLogContext context, List<ChangeLogEntry> changes) {
        if (changes == null || changes.isEmpty()) {
            return;
        }

        List<PermissionChangeLog> logs = new ArrayList<>(changes.size());
        LocalDateTime now = LocalDateTime.now();
        // 循环外解析一次：同一批多条 entry 共享同一 request_id（schema 列语义「同一次操作的
        // 多条记录通过此关联」；无上下文时合成单个 UUID，避免逐条分裂）
        String requestId = resolveRequestId(context.requestId());

        for (ChangeLogEntry entry : changes) {
            PermissionChangeLog cl = new PermissionChangeLog();
            cl.setTenantId(context.tenantId());
            cl.setEntityType(entry.entityType());
            cl.setEntityId(entry.entityId());
            cl.setOperation(entry.operation());
            cl.setOldSnapshot(entry.oldSnapshot());
            cl.setNewSnapshot(entry.newSnapshot());
            cl.setDiffSnapshot(entry.diffSnapshot());
            if (entry.oldSnapshot() != null) JsonValidationUtils.validateSnapshot(entry.oldSnapshot());
            if (entry.newSnapshot() != null) JsonValidationUtils.validateSnapshot(entry.newSnapshot());
            if (entry.diffSnapshot() != null) JsonValidationUtils.validateSnapshot(entry.diffSnapshot());
            cl.setAffectedAbstractUserIds(entry.affectedUserIds());
            cl.setAffectedAbstractRoleIds(entry.affectedRoleIds());
            cl.setChangeReason(context.changeReason());
            cl.setChangeSource(context.changeSource());
            cl.setRequestId(requestId);
            cl.setCreatedBy(context.operatorId());
            cl.setCreatedAt(now);
            logs.add(cl);
        }

        changeLogMapper.insertBatch(logs);
    }

    // ===== 操作日志记录 =====

    /**
     * 异步记录操作日志
     * <p>
     * 使用@Async注解在独立有界线程池中执行，不阻塞主业务流程。
     * REQUIRES_NEW 开启独立短事务（T-ACCESS-007 §8.2 事务分级）：
     * 即使未来调用点处于外层事务，本日志写入也在独立事务提交，
     * 与主业务事务互不干扰。
     * 方法体不吞异常：写入失败时异常传播至 {@code AsyncUncaughtExceptionHandler}
     * （AsyncConfig 统一告警），调用方兜底（如 AuthAppServiceImpl.safeRecordLoginLog）
     * 在入口处隔离影响。
     * </p>
     */
    @Override
    @Async
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void asyncRecordLog(OperationLogEntry entry) {
        insertOperationLog(entry);
    }

    /**
     * 冲突判定证据专属提交（T-ACCESS-152）：与 {@link #asyncRecordLog} 同构的独立短事务，
     * 但经专属池 {@code queryEvidenceExecutor} 提交——池满/停机时拒绝异常同步抛回提交方
     * （无 CallerRuns 降级），由 QueryAuditCollector 承接（去重标记回滚＋失败指标）。
     */
    @Override
    @Async("queryEvidenceExecutor")
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void asyncRecordQueryEvidence(OperationLogEntry entry) {
        insertOperationLog(entry);
    }

    /**
     * operation_log 统一落库（两异步入口共享）：列上限截断与 requestId 兜底在落点统一执行，
     * 确保任何路径都不因列值超长触发插入失败丢失审计；入口级 @OperationLog 切面
     * （OperationLogAspect）已在记录前截断，此处二次截断幂等兜底。
     */
    private void insertOperationLog(OperationLogEntry entry) {
        OperationLog opLog = new OperationLog();
        opLog.setTenantId(entry.tenantId());
        opLog.setModule(entry.module());
        opLog.setAction(entry.action());
        opLog.setTargetType(entry.targetType());
        opLog.setTargetId(truncate(entry.targetId(), TARGET_ID_MAX_LEN));
        opLog.setSummary(truncate(entry.summary(), SUMMARY_MAX_LEN));
        opLog.setOperatorId(entry.operatorId());
        opLog.setOperatorName(truncate(entry.operatorName(), OPERATOR_NAME_MAX_LEN));
        opLog.setIpAddress(entry.ipAddress());
        opLog.setRequestId(resolveRequestId(entry.requestId()));
        // request_url 同规则截断（2026-10-06 逐任务评审 P2）：该列为本表唯一漏防护列——
        // 网关拒绝审计链路允许 512 字符入参（GatewayDenialAuditReq @Size 512、网关侧
        // limited(...,512)），列宽 256，超长路径的拒绝留痕整条静默丢失且可被被审计方规避
        opLog.setRequestUrl(truncate(entry.requestUrl(), REQUEST_URL_MAX_LEN));
        // request_body 列随 T-ACCESS-025 参数序列化收敛停用（恒 NULL），不再写入
        opLog.setResponseCode(entry.responseCode());
        opLog.setCostTime(entry.costTime());
        opLog.setCreatedAt(LocalDateTime.now());
        operationLogMapper.insert(opLog);
    }

    /** operation_log.target_id 列上限（VARCHAR(256)） */
    private static final int TARGET_ID_MAX_LEN = 256;
    /** operation_log.summary 列上限（VARCHAR(512)） */
    private static final int SUMMARY_MAX_LEN = 512;
    /** operation_log.operator_name 列上限（VARCHAR(256)） */
    private static final int OPERATOR_NAME_MAX_LEN = 256;
    /** operation_log.request_url 列上限（VARCHAR(256)）；入参侧上限 512（网关拒绝审计） */
    private static final int REQUEST_URL_MAX_LEN = 256;

    /**
     * 审计 request_id 兜底合成（T-PERM-021 F1.d 定案：两列收紧 NOT NULL）。
     * <p>
     * HTTP 链路的上游已带真实请求 ID（RequestContext 第六要素）；无请求上下文的写入方
     * （内部动态日志/异步任务/bootstrap 等）为 null/空白时在此合成 UUID，
     * 保证落库恒非空。同一次请求的 operation_log 与 permission_change_log 行
     * 由上游同源值关联（JOIN 语义），仅无上下文行各自独立合成。
     * </p>
     */
    private static String resolveRequestId(String requestId) {
        return requestId != null && !requestId.isBlank() ? requestId : UUID.randomUUID().toString();
    }

    /**
     * 按列上限截断字符串；null 或未超长原样返回。
     */
    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }


}
