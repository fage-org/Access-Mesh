package cn.ac.fage.accessmesh.access.rule.dto.req;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 权限条件更新请求体
 * <p>
 * 用于更新权限条件的信息，包括名称、表达式、启用状态等。
 * 以业务键 code 定位（uk tenant+code，T-PERM-029 从内部主键 conditionId 切换），
 * code 本身不可更新。可下发属性不接受客户端指定：表达式变更时由服务端重新静态分析
 * （T-ACCESS-175）。
 * </p>
 *
 * @param code             条件编码，必填，定位键（创建后不可改，最长64字符）
 * @param name             条件名称，可选
 * @param expression       CEL 条件表达式，可选；给出时编译、规范化后覆盖
 * @param enabled          是否启用，可选
 * @param description      条件描述，可选
 * @param descriptionClear 显式清空 description 为 NULL，与新值同传拒绝
 */
public record ConditionUpdateReq(
    @NotBlank @Size(max = 64) String code,
    @Size(max = 128) String name,
    String expression,
    Boolean enabled,
    @Size(max = 512) @Pattern(regexp = "(?s)(?U).*\\S.*", message = "description 不能为空白")
    String description,
    Boolean descriptionClear
) {
    @AssertTrue(message = "description 与 descriptionClear 不能同时提供")
    @JsonIgnore
    public boolean isDescriptionConflictFree() {
        return description == null || !Boolean.TRUE.equals(descriptionClear);
    }

}
