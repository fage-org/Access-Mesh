package cn.ac.fage.accessmesh.access.engine.executor;

import cn.ac.fage.accessmesh.access.engine.kernel.TypeOperation;
import cn.ac.fage.accessmesh.perm.common.enums.ScopeMode;

import java.util.List;

/**
 * 一个范围要求的数据范围分组（四态之一）。
 * <p>
 * 四态取值沿契约 {@link ScopeMode}：DENIED=该范围操作未被任何授权覆盖；ALL=整类授权；
 * INSTANCE=落到具体实例；EMPTY=有授权覆盖但当前主资源下没有可操作对象。
 * </p>
 *
 * @param requirement 范围要求的类型—操作配对
 * @param mode        四态
 * @param items       INSTANCE 下的具体实例；其余三态为空
 */
public record ScopeGroup(TypeOperation requirement, ScopeMode mode, List<ScopeItem> items) {

    public ScopeGroup {
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 该范围操作未被覆盖：整组拒绝，不带任何实例。 */
    public static ScopeGroup denied(TypeOperation requirement) {
        return new ScopeGroup(requirement, ScopeMode.DENIED, List.of());
    }

    /** 范围内的一个实例。 */
    public record ScopeItem(String code, String codeType, String name) {}
}
