package cn.ac.fage.accessmesh.access.type.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 操作权限实体
 * <p>
 * 表示对资源可执行的操作类型，身份为 (tenant_id, resource_type, code)，主键 id 被授权行
 * （role_resource_permission.operation_permission_id）与依赖图直接引用。
 * 常见操作包括：查看(VIEW)、创建(CREATE)、更新(UPDATE)、删除(DELETE)、管理(MANAGE)等。
 * 操作之间的覆盖关系由 operation_implication 的有向无环边表达（T-ACCESS-172 去位掩码），
 * 引擎按资源类型装载边并计算传递闭包，实体本身不承载覆盖关系。
 * </p>
 *
 * @author AccessMesh Team
 */
@Getter
@Setter
@Table("operation_permission")
public class OperationPermission {

    /**
     * 操作权限唯一标识
     */
    @Id(keyType = KeyType.Auto)
    private Long id;

    /**
     * 租户ID，用于多租户隔离
     */
    private Long tenantId;

    /**
     * 资源类型
     */
    private Integer resourceType;

    /**
     * 操作编码，用于标识操作类型
     */
    private String code;

    /**
     * 操作名称
     */
    private String name;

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
