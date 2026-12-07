package cn.ac.fage.accessmesh.access.domain.dto.req;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 业务域更新请求体（T-ACCESS-169：支持更新 classificationDeclared 与 resourceTypeCodes）。
 */
public record BizDomainUpdateReq(
    @NotBlank @Size(max = 64) String domainCode,
    @Size(max = 128) String name,
    @Size(max = 512) String description,
    Boolean classificationDeclared,
    List<String> resourceTypeCodes
) {
    public BizDomainUpdateReq(String domainCode, String name, String description) {
        this(domainCode, name, description, null, null);
    }
}
