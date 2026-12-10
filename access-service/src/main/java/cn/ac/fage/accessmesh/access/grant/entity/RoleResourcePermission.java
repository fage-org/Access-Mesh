package cn.ac.fage.accessmesh.access.grant.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 角色资源权限实体
 * <p>
 * 表示角色对资源的操作权限配置。
 * 定义了角色可以执行哪些操作（operationPermissionId）、
 * 操作的资源范围（resourceEntityId）、权限条件（conditionId）等。
 * 支持权限继承（dependOn）和授权传递（canGrant）。
 * </p>
 * <p>
 * operationPermissionId 存储 operation_permission.id（T-ACCESS-172 取代 grantedBits）。
 * 操作覆盖由引擎按 operation_implication 传递闭包展开后，按操作 ID 精确查行。
 * </p>
 *
 * @author AccessMesh Team
 */
@Getter
@Setter
@Table("role_resource_permission")
public class RoleResourcePermission {

    /**
     * 角色资源权限唯一标识
     */
    @Id(keyType = KeyType.Auto)
    private Long id;

    /**
     * 租户ID，用于多租户隔离
     */
    private Long tenantId;

    /**
     * 抽象角色ID
     */
    private Long abstractRoleId;

    /**
     * 资源实体ID
     */
    private Long resourceEntityId;

    /**
     * 授予的操作ID
     * <p>
     * 存储 operation_permission.id，一行只对应一个操作定义。
     * </p>
     */
    private Long operationPermissionId;

    /**
     * 资源类型
     */
    private Integer resourceType;

    /**
     * 依赖的权限ID，用于权限继承关系
     */
    private Long dependOn;

    /**
     * 是否全部范围（true=全部范围，false=限定范围）
     */
    private Boolean scopeAll;

    /**
     * 是否可授权（true=可授权给他人，false=不可）
     */
    private Boolean canGrant;

    /**
     * 公共条件ID（引用 permission_condition），用于动态权限判断；与内联条件二选一
     */
    private Long conditionId;

    /**
     * 内联条件表达式（规范化 CEL 文本，T-ACCESS-175）：授权页随授权行创建、随行软删，
     * 不落 permission_condition；与 conditionId 二选一，三列同生同灭
     */
    private String inlineCondition;

    /**
     * inlineCondition 规范化文本的 SHA-256（64 位小写十六进制）；AUTO_DEP 派生行按它去重
     */
    private String inlineConditionHash;

    /**
     * 内联条件是否仅引用 request.*（服务端编译期 AST 静态分析置位）
     */
    private Boolean inlineGatewayEvaluable;

    /**
     * 授权来源，标识权限授予方式
     */
    private String grantSource;

    /**
     * 创建者用户ID
     */
    private Long createdBy;

    /**
     * 最后更新者用户ID
     */
    private Long updatedBy;

    /**
     * 删除者用户ID
     */
    private Long deletedBy;

    /**
     * 创建时间
     */
    private LocalDateTime createdAt;

    /**
     * 最后更新时间
     */
    private LocalDateTime updatedAt;

    /**
     * 删除时间
     */
    private LocalDateTime deletedAt;

    /**
     * 删除标记（0=未删除，其他=已删除）
     */
    private Long deleteFlag;
}
