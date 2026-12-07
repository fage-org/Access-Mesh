package cn.ac.fage.accessmesh.access.domain.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 业务域创建请求体（T-ACCESS-169：支持可选 classificationDeclared 与 resourceTypeCodes）。
 */
public record BizDomainCreateReq(
    @NotBlank @Size(max = 64)
    @Pattern(regexp = "^[A-Z][A-Z0-9_]*$", message = "业务域编码必须以大写字母开头，仅含大写字母/数字/下划线")
    String code,
    @NotBlank @Size(max = 128) String name,
    @Size(max = 512) String description,
    Boolean global,
    Boolean classificationDeclared,
    List<String> resourceTypeCodes
) {
    public BizDomainCreateReq(String code, String name, String description, Boolean global) {
        this(code, name, description, global, null, null);
    }
}
