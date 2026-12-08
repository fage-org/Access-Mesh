package cn.ac.fage.accessmesh.access.resource.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;
import java.time.LocalDateTime;
import com.mybatisflex.annotation.Column;
import cn.ac.fage.accessmesh.access.infrastructure.JsonbStringTypeHandler;

/** 依赖声明发布持久事实，事务由应用服务管理。 */
@Getter
@Setter
@Table("permission_dependency_declaration")
public class PermissionDependencyDeclaration {

    /** compile_status 值域（DDL CHECK ck_dependency_declaration_state 同域；消费/判读唯一引用点，禁字面量散布）。 */
    public static final String COMPILE_STATUS_RESOLVED = "RESOLVED";
    public static final String COMPILE_STATUS_REJECTED = "REJECTED";

    @Id(keyType = KeyType.Auto)
    private Long id;
    private Long tenantId;
    private String sourceService;
    private String declarationKey;
    private String businessKey;
    private String businessKeyHash;
    @Column(typeHandler = JsonbStringTypeHandler.class)
    private String declarationPayload;
    private String semanticHash;
    private String compileStatus;
    private String rejectReason;
    private Long sourceResourceId;
    private Long targetResourceId;
    /** 触发操作 ID（operation_permission.id，无物理外键）；空=任意操作触发。 */
    private Long sourceOperationId;
    /** 目标操作 ID 的 JSON 数组文本（RESOLVED 时非空；jsonb 列经 TypeHandler 写入）。 */
    @Column(typeHandler = JsonbStringTypeHandler.class)
    private String requiredOperationIds;
    private Long createdBy;
    private Long updatedBy;
    private Long deletedBy;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime deletedAt;
    private Long deleteFlag;
}
