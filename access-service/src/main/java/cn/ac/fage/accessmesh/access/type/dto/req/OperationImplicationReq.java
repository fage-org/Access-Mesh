package cn.ac.fage.accessmesh.access.type.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 操作蕴含边请求体（T-ACCESS-172）
 * <p>
 * 以业务键定位两端操作：parentOperationCode 指向的操作覆盖 impliedOperationCode 指向的操作，
 * 两端须属于同一资源类型。用于蕴含边的增加与移除。
 * </p>
 *
 * @param resourceTypeCode     资源类型编码，必填
 * @param parentOperationCode  覆盖方操作编码，必填
 * @param impliedOperationCode 被覆盖操作编码，必填
 */
public record OperationImplicationReq(
    @NotBlank
    @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "资源类型编码必须以大写字母开头，仅含大写字母/数字/下划线")
    String resourceTypeCode,
    @NotBlank
    @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "操作编码必须以大写字母开头，仅含大写字母/数字/下划线")
    String parentOperationCode,
    @NotBlank
    @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "操作编码必须以大写字母开头，仅含大写字母/数字/下划线")
    String impliedOperationCode
) {}
