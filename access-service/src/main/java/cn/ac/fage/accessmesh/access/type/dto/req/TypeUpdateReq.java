package cn.ac.fage.accessmesh.access.type.dto.req;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 类型定义更新请求体（T-ACCESS-169：强约束安全字段独立传递，extra 仅保留纯展示/非安全属性并支持显式清空）。
 */
public record TypeUpdateReq(
    @NotNull Long typeId,
    String name,
    @Pattern(regexp = "(?s)(?U).*\\S.*", message = "description 不能为空白；清空请传 descriptionClear=true")
    String description,
    Integer sortOrder,
    @Pattern(regexp = "(?s)(?U).*\\S.*", message = "extra 不能为空白；清空请传 extraClear=true")
    String extra,
    Boolean descriptionClear,
    Boolean extraClear,
    @Size(max = 16) String managedMode,
    @Size(max = 128) String syncSourceService,
    @Size(max = 16) String associationMode,
    List<String> associationParentTypeCodes,
    List<String> subPermChildTypeCodes,
    @Size(max = 64) String ownerRoleTypeCode,
    @Size(max = 64) String ownerRoleExternalId
) {
    public TypeUpdateReq(Long typeId, String name, String description, Integer sortOrder,
                         String extra, Boolean descriptionClear, Boolean extraClear) {
        this(typeId, name, description, sortOrder, extra, descriptionClear, extraClear,
            null, null, null, null, null, null, null);
    }

    @AssertTrue(message = "description 与 descriptionClear 不能同时提供（清空请只传 descriptionClear=true）")
    @JsonIgnore
    public boolean isDescriptionConflictFree() {
        return description == null || !Boolean.TRUE.equals(descriptionClear);
    }

    @AssertTrue(message = "extra 与 extraClear 不能同时提供（清空请只传 extraClear=true）")
    @JsonIgnore
    public boolean isExtraConflictFree() {
        return extra == null || !Boolean.TRUE.equals(extraClear);
    }
}
