package cn.ac.fage.accessmesh.access.engine.kernel;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 描述块：清单类结果的展示用不可变快照（资源、角色、操作定义与专属范围）。
 * <p>
 * 各 Map 保持装载顺序的只读视图，消费方按目录顺序展开覆盖操作，输出需要稳定。
 * </p>
 *
 * @param resources           资源实体 ID → 描述
 * @param roles               角色 ID → 描述
 * @param operations          操作 ID → 操作定义（按资源类型目录装载顺序）
 * @param requestedOperations 请求的类型—操作配对 → 操作定义；未找到的配对不在其中
 * @param exclusiveScopes     资源类型值 → 当前主资源上下文内的专属资源（EXCLUSIVE 类型的有效对象）
 */
public record Descriptions(Map<Long, ResourceDescription> resources, Map<Long, RoleDescription> roles,
                           Map<Long, OperationDefinition> operations,
                           Map<TypeOperation, OperationDefinition> requestedOperations,
                           Map<Integer, List<ResourceDescription>> exclusiveScopes) {

    public Descriptions {
        resources = orderedUnmodifiable(resources);
        roles = orderedUnmodifiable(roles);
        operations = orderedUnmodifiable(operations);
        requestedOperations = orderedUnmodifiable(requestedOperations);
        var scopes = new LinkedHashMap<Integer, List<ResourceDescription>>();
        exclusiveScopes.forEach((type, rows) -> scopes.put(type, List.copyOf(rows)));
        exclusiveScopes = Collections.unmodifiableMap(scopes);
    }

    public Descriptions(Map<Long, ResourceDescription> resources, Map<Long, RoleDescription> roles,
                        Map<Long, OperationDefinition> operations,
                        Map<TypeOperation, OperationDefinition> requestedOperations) {
        this(resources, roles, operations, requestedOperations, Map.of());
    }

    /** 空描述块。 */
    public static Descriptions empty() {
        return new Descriptions(Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    private static <K, V> Map<K, V> orderedUnmodifiable(Map<K, V> source) {
        var copy = new LinkedHashMap<K, V>();
        source.forEach(copy::put);
        return Collections.unmodifiableMap(copy);
    }
}
