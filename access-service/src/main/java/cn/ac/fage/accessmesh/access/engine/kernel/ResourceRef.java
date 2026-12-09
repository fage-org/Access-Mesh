package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 资源引用封闭变体。
 * <p>
 * {@link TypeOnly} 只判定类型级授权；{@link ByCode} 是业务编码；{@link ByEntityId} 只表示
 * {@code resource_entity.id}——sys_user.id、roleId、type_definition.id 不得混入，也不能把 Long
 * 转字符串塞进 {@link ByCode}。
 * </p>
 */
public sealed interface ResourceRef permits TypeOnly, ByCode, ByEntityId {

    /** 具体资源引用的结构校验：业务编码非空白、实体 ID 为正数；否则按结构错误拒绝（零权限 I/O）。 */
    static void requireLocated(ResourceRef resource, String at) {
        if (resource instanceof ByCode code && (code.code() == null || code.code().isBlank())) {
            throw new QueryValidationException(at + " ByCode.code 不能为空");
        }
        if (resource instanceof ByEntityId entity && entity.entityId() <= 0) {
            throw new QueryValidationException(at + " ByEntityId.entityId 必须为正数: " + entity.entityId());
        }
    }
}
