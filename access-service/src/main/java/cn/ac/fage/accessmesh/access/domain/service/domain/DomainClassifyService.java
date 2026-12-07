package cn.ac.fage.accessmesh.access.domain.service.domain;

import cn.ac.fage.accessmesh.access.domain.enums.DomainQueryMode;

import java.util.Map;
import java.util.Set;

/**
 * 域分类领域服务（T-ACCESS-169：基于 {@code biz_domain.classification_declared} 与
 * {@code biz_domain_resource_type} 逻辑关系表，移除零调用方法 {@code matchesTypeCode}/{@code getClassifiedTypeCodes}）。
 * <p>
 * 全局域（{@code global=true}）双态语义：
 * {@code classification_declared = true} 且关联表无行表示显式空集；
 * {@code false} 表示无声明动态补集（未被其他非全局域认领的资源类型）。
 * 多域重叠认领反查按 {@code biz_domain.id ASC} 确定性排序；类型码统一全大写标准化。
 * 权限查询管线不感知业务域。
 * </p>
 */
public interface DomainClassifyService {

    /**
     * 批量预载域查询模式覆盖的资源类型码集合（全大写标准化）。
     */
    Set<String> preloadCoveredTypeCodes(Long tenantId, DomainQueryMode mode, String domainCode);

    /**
     * 批量反查资源类型所属业务域（多域重叠按 {@code biz_domain.id ASC} 确定性命中），
     * 未被非全局域认领的类型归入全局域。
     *
     * @return 资源类型码（原输入值）到业务域 ID 的映射
     */
    Map<String, Long> findDomainIdsByTypeCodes(Long tenantId, Set<String> resourceTypeCodes);
}
