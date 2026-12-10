package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 条件求值的资源上下文（CEL {@code resource.typeCode} / {@code resource.code} 的绑定值，T-ACCESS-175）。
 * <p>
 * 取被访问资源：判定目标按子句定位的资源、准入要求的资源类型。{@code code} 为空表示未定位到具体资源
 * （类型级目标/准入/整类授权行）——表达式引用 {@code resource.code} 时按未绑定处理（不通过）。
 * </p>
 *
 * @param typeCode 资源类型码
 * @param code     资源业务编码，可空
 */
public record ResourceContext(String typeCode, String code) {
}
