package cn.ac.fage.accessmesh.access.domain.dto.resp;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 业务域响应体（T-ACCESS-169：新增 classificationDeclared 与 resourceTypeCodes 取代 domain_config CLASSIFY）。
 */
public record BizDomainResp(
    Long id,
    Long tenantId,
    String code,
    String name,
    String description,
    Boolean global,
    Boolean classificationDeclared,
    List<String> resourceTypeCodes,
    LocalDateTime createdAt
) {}
