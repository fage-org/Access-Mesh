package cn.ac.fage.accessmesh.access.engine.vo;

/**
 * 角色权限条目记录类（T-PERM-018 提升为顶层 record）。
 * <p>
 * 表示单个权限配置的详细信息，包含资源、操作、条件、授权来源等完整信息。
 * 作为 {@code ROLE_PERM_SNAPSHOT} 缓存值 {@code List<RolePermEntry>} 的元素（条件评估前、
 * 互斥过滤前的原始权限记录），由新引擎 GRANT_LIST 读路径（QueryReadSupport 角色清单装载）消费
 * ——R2 缓存边界例外保留对象（设计 §5/§9.1）。
 * </p>
 * <p>
 * operationPermissionId 存储 {@code operation_permission.id}（T-ACCESS-172 取代 grantedBits），
 * operationCode 从操作定义反查填充；操作覆盖由引擎按蕴含边闭包计算，条目本身不展开。
 * </p>
 *
 * @param permissionId          权限ID
 * @param roleId                角色ID
 * @param resourceEntityId      资源实体ID
 * @param resourceCode          资源编码
 * @param resourceType          资源类型值
 * @param operationPermissionId 授予的操作ID
 * @param operationCode         操作编码
 * @param grantSource           授权来源
 * @param canGrant              是否可授权他人
 * @param conditionId           条件ID
 * @param hasCondition          是否有条件
 * @param dependOn              依赖权限ID
 * @param scopeAll              是否全部范围（true=全部范围，false=限定范围）
 */
public record RolePermEntry(
    Long permissionId,
    Long roleId,
    Long resourceEntityId,
    String resourceCode,
    Integer resourceType,
    Long operationPermissionId,
    String operationCode,
    String grantSource,
    Boolean canGrant,
    Long conditionId,
    boolean hasCondition,
    Long dependOn,
    Boolean scopeAll
) {}
