package cn.ac.fage.accessmesh.access.rule.entity;

import com.mybatisflex.annotation.Id;
import com.mybatisflex.annotation.KeyType;
import com.mybatisflex.annotation.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 权限条件实体（公共条件模板，T-ACCESS-175）
 * <p>
 * 一行一条 CEL 表达式；授权页内联条件不落本表，随授权行存
 * {@code role_resource_permission.inline_condition}。
 * </p>
 *
 * @author AccessMesh Team
 */
@Getter
@Setter
@Table("permission_condition")
public class PermissionCondition {

    /**
     * 权限条件唯一标识
     */
    @Id(keyType = KeyType.Auto)
    private Long id;

    /**
     * 租户ID，用于多租户隔离
     */
    private Long tenantId;

    /**
     * 条件编码，用于标识和引用
     */
    private String code;

    /**
     * 条件名称
     */
    private String name;

    /**
     * CEL 条件表达式（规范化文本）：结果类型 bool，写入口经共享 CEL 运行时编译通过后落库
     */
    private String expression;

    /**
     * 启用状态（true=启用，false=禁用）
     */
    private Boolean enabled;

    /**
     * 是否仅引用 {@code request.*}：服务端编译期 AST 静态分析自动置位，客户端不可写。
     * <p>
     * true 时表达式可随接口快照下发 Gateway 本地重评；引用 {@code subject.*} / {@code resource.*}
     * 的条件需要服务端上下文，恒为 false。
     * </p>
     */
    private Boolean gatewayEvaluable;

    /**
     * 条件描述，说明条件用途和效果
     */
    private String description;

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
