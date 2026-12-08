package cn.ac.fage.accessmesh.access.resource.service.domain;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 依赖声明 {@code required_operation_ids}（JSONB 正整数操作 ID 数组）的唯一读写口径（T-ACCESS-172）。
 * <p>
 * 实体字段以 JSON 文本承载（同其他 JSONB 列的 String 映射约定）；解析失败或形态不符时返回空集合，
 * 不抛出——该列由编译器写入，读侧（来源解释、引用守卫的内存复核）不应因坏数据放大为技术故障。
 * </p>
 */
public final class DependencyOperationIds {

    private static final JsonMapper MAPPER = JsonMapper.builder().configureForJackson2().build();
    private static final TypeReference<List<Long>> LONG_LIST = new TypeReference<>() {
    };

    private DependencyOperationIds() {
    }

    /** JSONB 文本 → 操作 ID 列表（保持存储顺序）；null/空数组/非法文本返回空列表。 */
    public static List<Long> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<Long> values = MAPPER.readValue(json, LONG_LIST);
            if (values == null) {
                return List.of();
            }
            return values.stream().filter(id -> id != null && id > 0).toList();
        } catch (RuntimeException malformed) {
            return List.of();
        }
    }

    /** JSONB 文本是否声明了指定操作。 */
    public static boolean contains(String json, Long operationId) {
        return operationId != null && parse(json).contains(operationId);
    }

    /** 操作 ID 集合 → JSONB 文本（去重保序；空集合序列化为空数组）。 */
    public static String format(Collection<Long> operationIds) {
        return MAPPER.writeValueAsString(operationIds == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(operationIds)));
    }
}
