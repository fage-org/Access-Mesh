package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.support.LogCapture;

/**
 * 测试工具：捕获根级证据输出器的 {@code CONFLICT_DETECTED} WARN 日志。
 * <p>
 * 跨包测试（characterization 等）经本类统一取得 {@link QueryAuditCollector} 的 logger 捕获器。
 * </p>
 */
public final class QueryEvidenceCapture {

    private QueryEvidenceCapture() {
    }

    /** 捕获证据输出器的 WARN 日志（try-with-resources 使用）。 */
    public static LogCapture open() {
        return LogCapture.warn(QueryAuditCollector.class);
    }
}
