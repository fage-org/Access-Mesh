package cn.ac.fage.accessmesh.access.engine.kernel;

import cn.ac.fage.accessmesh.access.type.entity.OperationPermission;
import cn.ac.fage.accessmesh.access.type.service.domain.OperationPermissionDomainService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 引擎单测的操作目录夹具（T-ACCESS-172 去位掩码）：操作行 + 蕴含边，按被 mock 的目录读取
 * {@code selectCatalogsByResourceTypes} 的请求类型子集返回 {@link OperationCatalog}。
 * 每个测试类持有一个实例、逐用例清空，不共享可变状态。
 */
final class CatalogFixture {
    /** REPORT（类型值 1）的预置操作 ID：VIEW=11、UPDATE=12（UPDATE 覆盖 VIEW）。 */
    static final long REPORT_VIEW = 11L;
    static final long REPORT_UPDATE = 12L;

    private final List<OperationPermission> operations = new ArrayList<>();
    private final Map<Long, Set<Long>> implied = new LinkedHashMap<>();

    /** 登记一个操作定义；impliedIds 为它直接覆盖的同类型操作 ID。 */
    OperationPermission add(long id, int type, String code, Long... impliedIds) {
        OperationPermission row = new OperationPermission();
        row.setId(id);
        row.setTenantId(1L);
        row.setResourceType(type);
        row.setCode(code);
        row.setName(code);
        operations.add(row);
        implied.put(id, Set.copyOf(Arrays.asList(impliedIds)));
        return row;
    }

    void clear() {
        operations.clear();
        implied.clear();
    }

    void remove(long id) {
        operations.removeIf(operation -> operation.getId() == id);
        implied.remove(id);
    }

    /** 目录中（类型值, 操作码）对应的操作 ID；未登记即测试夹具错误。 */
    long operationId(int type, String code) {
        return operations.stream().filter(operation -> operation.getResourceType() == type && code.equals(operation.getCode()))
            .map(OperationPermission::getId).findFirst()
            .orElseThrow(() -> new AssertionError("fixture operation not registered: " + type + ":" + code));
    }

    Map<Integer, OperationCatalog> catalogs(Set<Integer> requestedTypes) {
        return OperationCatalog.byType(operations.stream()
            .filter(operation -> requestedTypes.contains(operation.getResourceType()))
            .map(operation -> OperationDefinition.of(operation, implied.getOrDefault(operation.getId(), Set.of())))
            .toList());
    }

    /** 把目录接到被 mock 的操作目录读取上（租户 1）。 */
    void stub(OperationPermissionDomainService mock) {
        when(mock.selectCatalogsByResourceTypes(eq(1L), anySet()))
            .thenAnswer(invocation -> catalogs(invocation.getArgument(1)));
    }

    /** 由操作定义直接构造类型目录（一次性桩用）；定义携带的蕴含边参与闭包。 */
    static Map<Integer, OperationCatalog> ofDefinitions(OperationDefinition... definitions) {
        return OperationCatalog.byType(List.of(definitions));
    }

    /** 操作定义（租户 1）；impliedIds 为它直接覆盖的同类型操作 ID。 */
    static OperationDefinition definition(long id, int type, String code, Long... impliedIds) {
        return new OperationDefinition(id, type, code, code, 1L, null, null, null, null, null, null, 0L,
            Set.copyOf(Arrays.asList(impliedIds)));
    }

    /** 把固定操作定义接到被 mock 的操作目录读取上（租户 1，按请求类型子集返回）。 */
    static void stub(OperationPermissionDomainService mock, OperationDefinition... definitions) {
        when(mock.selectCatalogsByResourceTypes(eq(1L), anySet())).thenAnswer(invocation -> {
            Set<Integer> requested = invocation.getArgument(1);
            return OperationCatalog.byType(Arrays.stream(definitions)
                .filter(definition -> requested.contains(definition.resourceType())).toList());
        });
    }
}
