package cn.ac.fage.accessmesh.access.engine.query;

/**
 * 退役锁负向自证夹具（T-ACCESS-173）：故意占用已退役的混批协议壳 FQCN
 * {@code cn.ac.fage.accessmesh.access.engine.query.QueryRequest}，证明
 * {@code QueryBoundaryArchitectureTest} 的退役锁对混批协议壳在主源码复活有牙
 * （{@code engine.dto.PermResult} 同款形态）。
 * <p>
 * 仅存在于测试源集（主扫描面 {@code DO_NOT_INCLUDE_TESTS} 永不导入）；
 * 由退役锁的负向自证用例经专用 ClassFileImporter 单独导入断言必红。
 * 不是请求类型，不得被任何测试或主代码引用。
 * </p>
 */
public class QueryRequest {
}
