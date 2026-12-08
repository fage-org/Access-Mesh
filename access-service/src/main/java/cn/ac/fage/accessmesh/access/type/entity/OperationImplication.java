package cn.ac.fage.accessmesh.access.type.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 操作蕴含边实体（operation_implication）
 * <p>
 * parentOpId 指向的操作覆盖 impliedOpId 指向的操作；两端为同租户、同 resourceType 的有效操作。
 * 边在有向无环约束下维护（写入口判环），删除为物理删除（不软删）。
 * </p>
 *
 * @author AccessMesh Team
 */
@Getter
@Setter
@Table("operation_implication")
public class OperationImplication {

    /**
     * 蕴含边唯一标识
     */
    @Id(keyType = KeyType.Auto)
    private Long id;

    /**
     * 租户ID，用于多租户隔离
     */
    private Long tenantId;

    /**
     * 两端操作所属资源类型
     */
    private Integer resourceType;

    /**
     * 覆盖方操作 ID（operation_permission.id）
     */
    private Long parentOpId;

    /**
     * 被覆盖操作 ID（operation_permission.id）
     */
    private Long impliedOpId;

    /**
     * 创建时间
     */
    private LocalDateTime createdAt;

    /**
     * 创建者用户ID
     */
    private Long createdBy;
}
