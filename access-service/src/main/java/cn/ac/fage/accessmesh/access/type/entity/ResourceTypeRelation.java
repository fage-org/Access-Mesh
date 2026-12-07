package cn.ac.fage.accessmesh.access.type.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 资源类型逻辑关系实体（无物理外键，以 {@code type_definition.id} 逻辑关联）。
 * <p>
 * 按 {@code relationKind} 严格隔离两类职责：
 * <ul>
 *   <li>{@link #KIND_ASSOCIATION_PARENT}：专属/通用子类型允许归属或引用的主资源类型，运行时自动允许作为该主类型的授权子权限；</li>
 *   <li>{@link #KIND_SUB_PERM_CHILD}：独立维护的普通子权限白名单，不按业务域分叉，且彻底取消通配 {@code *}。</li>
 * </ul>
 * </p>
 */
@Getter
@Setter
@Table("resource_type_relation")
public class ResourceTypeRelation {

    public static final String KIND_ASSOCIATION_PARENT = "ASSOCIATION_PARENT";
    public static final String KIND_SUB_PERM_CHILD = "SUB_PERM_CHILD";

    @Id(keyType = KeyType.Auto)
    private Long id;

    private Long tenantId;

    private Long parentTypeId;

    private Long childTypeId;

    private String relationKind;

    private Long createdBy;

    private LocalDateTime createdAt;
}
