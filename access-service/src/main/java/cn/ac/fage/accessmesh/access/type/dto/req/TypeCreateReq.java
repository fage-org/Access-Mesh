package cn.ac.fage.accessmesh.access.type.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 类型定义创建请求体
 * <p>
 * 用于创建新的类型定义。typeValue 由服务端在 tenant+typeKey 内自动分配
 * （全量行 max+1，软删不复用；resource_type 另跳过退役值）；typeCode 可选，留空时服务端按
 * {@code <TYPEKEY大写>_<typeValue>} 生成（如 RESOURCE_TYPE_12）；isSystem 不可由 API 创建（系统预置仅走租户初始化种子）。
 * 长度约束对齐 schema type_definition 列宽。
 * </p>
 *
 * @param typeKey     类型键，必填，用于分类（≤64）
 * @param typeCode    类型编码，可选，对外稳定编码（留空则服务端生成，≤64）
 * @param name        类型名称，必填（≤128）
 * @param description 类型描述，可选（≤512）
 * @param sortOrder   排序顺序，可选
 * @param extra       扩展属性JSON，可选（grantOriginRole 键由服务端维护，客户端携带拒绝 20044）
 * @param ownerRoleTypeCode   类型所有者角色类型编码，可选（仅 typeKey=resource_type 消费；
 *                            缺省 BASIC_ROLE；与授权页同一套角色业务键，T-PERM-062）
 * @param ownerRoleExternalId 类型所有者角色外部ID，可选（缺省 bootstrap-admin；持久化于
 *                            extra.grantOriginRole，创建即落 AUTHORITY_ROOT 首授基座）
 */
public record TypeCreateReq(
    @NotBlank @Size(max = 64) String typeKey,
    @Size(max = 64)
    @Pattern(regexp = "^$|^[A-Z][A-Z0-9_]*$", message = "类型编码必须以大写字母开头，仅含大写字母/数字/下划线（留空由服务端生成）")
    String typeCode,
    @NotBlank @Size(max = 128) String name,
    @Size(max = 512) @Pattern(regexp = "(?s)(?U).*\\S.*", message = "description 不能为空白") String description,
    Integer sortOrder,
    @Pattern(regexp = "(?s)(?U).*\\S.*", message = "extra 不能为空白") String extra,
    @Size(max = 64) String ownerRoleTypeCode,
    @Size(max = 64) String ownerRoleExternalId
) {}
