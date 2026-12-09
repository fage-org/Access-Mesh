package cn.ac.fage.accessmesh.access.engine.kernel;

import java.util.Set;

/**
 * 主资源上下文要求（子权限所依赖的父权限判定入参）。
 * <p>
 * 父要求只支持一层（不能再嵌套父）；绑定的是父授权记录，不是父资源。
 * 空父操作集不代表不限操作。同值判定按字段字面值判等（如 ByCode 的 codeType=null 与空串
 * 视为不同值），调用方负责构造前归一；同一次执行内同值父要求只判定一次。
 * 结构错误（父类型码空白、未定位到具体主资源、父资源编码空白或实体 ID 非正数、父操作集为空或
 * 含空白操作码）在构造时以 {@link QueryValidationException} 拒绝。
 * </p>
 *
 * @param resourceTypeCode 父资源类型码，非空白
 * @param resource         父资源引用，定位到具体主资源（{@link ByCode} 或 {@link ByEntityId}）
 * @param operationCodes   父操作码集合，非空且不含空白码
 */
public record ParentRequirement(String resourceTypeCode, ResourceRef resource, Set<String> operationCodes) {

    public ParentRequirement {
        if (resourceTypeCode == null || resourceTypeCode.isBlank()) {
            throw new QueryValidationException("主资源类型码不能为空");
        }
        if (resource == null || resource instanceof TypeOnly || operationCodes == null || operationCodes.isEmpty()) {
            throw new QueryValidationException("主资源上下文必须定位到具体主资源并给出父操作");
        }
        ResourceRef.requireLocated(resource, "主资源上下文");
        for (String operationCode : operationCodes) {
            if (operationCode == null || operationCode.isBlank()) {
                throw new QueryValidationException("父操作码不能为空");
            }
        }
        operationCodes = Set.copyOf(operationCodes);
    }
}
