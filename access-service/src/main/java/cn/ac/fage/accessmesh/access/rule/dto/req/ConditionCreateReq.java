package cn.ac.fage.accessmesh.access.rule.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 权限条件创建请求体
 * <p>
 * 用于创建新的权限条件（公共条件模板）。可下发属性不接受客户端指定：由服务端编译期
 * AST 静态分析自动判定（T-ACCESS-175）。
 * </p>
 *
 * @param code        条件编码，必填，唯一标识（uk tenant+code，创建后不可改，最长64字符）
 * @param name        条件名称，必填，用于显示
 * @param expression  CEL 条件表达式，必填；服务端编译、规范化后落库，未通过返回 20031
 * @param enabled     是否启用，可选，默认 true
 * @param description 条件描述，可选
 */
public record ConditionCreateReq(
    @NotBlank @Size(max = 64) String code,
    @NotBlank @Size(max = 128) String name,
    @NotBlank String expression,
    Boolean enabled,
    @Size(max = 512) @Pattern(regexp = "(?s)(?U).*\\S.*", message = "description 不能为空白") String description
) {}
