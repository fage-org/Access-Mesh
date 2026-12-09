package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 引擎请求的结构错误。
 * <p>
 * 空目标/空子句、空类型/操作、非法实体 ID、重复目标键与目标内类型级/实例子句混用，
 * 在请求构造或执行前拒绝时抛出；外部参数错误映射保留在适配层（普通 DTO 校验不收敛到本异常）。
 * 与技术故障（{@link QueryExecutionException}：DB/缓存/规则装载）严格分界。
 * </p>
 */
public class QueryValidationException extends RuntimeException {

    public QueryValidationException(String message) {
        super(message);
    }
}
