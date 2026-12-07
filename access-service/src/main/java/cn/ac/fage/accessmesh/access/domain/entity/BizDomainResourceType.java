package cn.ac.fage.accessmesh.access.domain.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 业务域与资源类型逻辑关联实体（无物理外键，以 {@code biz_domain.id} 与 {@code type_definition.id} 逻辑关联）。
 */
@Getter
@Setter
@Table("biz_domain_resource_type")
public class BizDomainResourceType {

    @Id(keyType = KeyType.Auto)
    private Long id;

    private Long tenantId;

    private Long bizDomainId;

    private Long resourceTypeId;

    private Long createdBy;

    private LocalDateTime createdAt;
}
