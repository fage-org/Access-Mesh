package cn.ac.fage.accessmesh.access.engine.core;

import java.util.Map;
import java.util.Optional;

/**
 * 主体画像读取端口（CEL {@code subject.*} 绑定的数据来源，T-ACCESS-175）。
 * <p>
 * 条件求值器只在表达式引用 {@code subject.*} 时按需读取，一次执行至多读一次。
 * </p>
 */
@FunctionalInterface
public interface SubjectProfileSource {

    /** 按内部用户 ID 读主体画像；用户不存在/已删除/已禁用时返回 empty（此时 subject.* 不绑定）。 */
    Optional<Profile> load(Long tenantId, Long userId);

    /**
     * 主体画像。
     *
     * @param typeCode   主体类型码（如 LOCAL_USER）
     * @param externalId 外部业务系统唯一标识
     * @param attrs      扩展属性（JSON 值映射）
     */
    record Profile(String typeCode, String externalId, Map<String, Object> attrs) {
    }
}
