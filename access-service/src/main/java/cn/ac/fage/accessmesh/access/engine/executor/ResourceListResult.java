package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.CollectionStatus;
import cn.ac.fage.accessmesh.access.engine.kernel.Descriptions;
import cn.ac.fage.accessmesh.access.engine.kernel.EffectiveOperationEntry;
import cn.ac.fage.accessmesh.access.engine.kernel.GrantFact;
import cn.ac.fage.accessmesh.access.engine.kernel.PresentationEntry;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 可访问资源清单结果：评估后保留的授权事实与其展示投影。
 * <p>
 * 清单只说明「主体持有哪些授权」，不是对某个具体业务请求的最终许可。展示投影均只引用真实授权：
 * 展开行（父/子）不改授权的资源、条件与父绑定，有效操作行保留授权行直接授予的操作。
 * </p>
 *
 * @param executionId       本次执行标识
 * @param evaluatedAt       固定评估时刻
 * @param status            聚合状态（无角色 / 无候选 / 全被剔除 / 有保留事实）
 * @param retained          评估后保留的授权事实
 * @param presentation      展示投影：ORIGINAL=保留事实自身，PARENT/CHILD=同一授权展开到的父/子实例
 * @param effectiveOperations 保留事实经操作目录传递覆盖展开到的操作
 * @param descriptions      描述块（资源、角色、操作定义）
 * @param resourceTypeCodes 清单涉及的资源类型值 → 类型码
 */
public record ResourceListResult(String executionId, LocalDateTime evaluatedAt, CollectionStatus status,
                                 List<GrantFact> retained, List<PresentationEntry> presentation,
                                 List<EffectiveOperationEntry> effectiveOperations, Descriptions descriptions,
                                 Map<Integer, String> resourceTypeCodes) {

    public ResourceListResult {
        Objects.requireNonNull(status, "status 不能为空");
        retained = retained == null ? List.of() : List.copyOf(retained);
        presentation = presentation == null ? List.of() : List.copyOf(presentation);
        effectiveOperations = effectiveOperations == null ? List.of() : List.copyOf(effectiveOperations);
        descriptions = descriptions == null ? Descriptions.empty() : descriptions;
        resourceTypeCodes = resourceTypeCodes == null ? Map.of() : Map.copyOf(resourceTypeCodes);
    }
}
