package cn.ac.fage.accessmesh.access.type.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 类型定义创建请求体（T-ACCESS-169：安全元数据切换为强类型顶层字段，extra 禁止携带旧安全键）。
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
    @Size(max = 64) String ownerRoleExternalId,
    @Size(max = 16) String managedMode,
    @Size(max = 128) String syncSourceService,
    @Size(max = 16) String associationMode,
    List<String> associationParentTypeCodes,
    List<String> subPermChildTypeCodes
) {
    public TypeCreateReq(String typeKey, String typeCode, String name, String description,
                         Integer sortOrder, String extra, String ownerRoleTypeCode, String ownerRoleExternalId) {
        this(typeKey, typeCode, name, description, sortOrder, extra, ownerRoleTypeCode, ownerRoleExternalId,
            null, null, null, null, null);
    }
}
