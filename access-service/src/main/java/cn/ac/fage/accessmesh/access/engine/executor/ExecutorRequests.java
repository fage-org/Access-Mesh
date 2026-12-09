package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.QueryValidationException;
import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;

/**
 * 执行器请求的结构校验工具：必填项缺失与形状错误一律按结构错误（{@link QueryValidationException}）
 * 在请求构造时拒绝——零权限 I/O，也不是技术故障。
 */
final class ExecutorRequests {

    private ExecutorRequests() {}

    static <T> T require(T value, String message) {
        if (value == null) {
            throw new QueryValidationException(message);
        }
        return value;
    }

    /** 类型—操作配对的两个码都不能为空白：空白码不是「未知操作」，不得落进权限读取。 */
    static TypeOperation requireOperation(TypeOperation operation, String message) {
        if (operation == null || operation.resourceTypeCode() == null || operation.resourceTypeCode().isBlank()
            || operation.operationCode() == null || operation.operationCode().isBlank()) {
            throw new QueryValidationException(message);
        }
        return operation;
    }
}
