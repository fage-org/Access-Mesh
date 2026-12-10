package cn.ac.fage.accessmesh.perm.common.cel;

/**
 * CEL 条件运行时参数：表达式长度上限（按码点计）、AST 节点数上限、编译缓存容量。
 *
 * @param maxExpressionLength 表达式码点数上限
 * @param maxAstNodes         解析期 AST 节点数上限（约束表达式复杂度，拒绝超长名单等资源消耗型条件）
 * @param compiledCacheSize   编译结果缓存条目数上限（LRU）
 */
public record CelRuntimeOptions(int maxExpressionLength, int maxAstNodes, int compiledCacheSize) {

    public CelRuntimeOptions {
        if (maxExpressionLength <= 0) {
            throw new IllegalArgumentException("maxExpressionLength 必须为正数");
        }
        if (maxAstNodes <= 0) {
            throw new IllegalArgumentException("maxAstNodes 必须为正数");
        }
        if (compiledCacheSize <= 0) {
            throw new IllegalArgumentException("compiledCacheSize 必须为正数");
        }
    }

    /** 默认参数：长度 4096 码点、AST 节点 1000、编译缓存 4096 条。 */
    public static CelRuntimeOptions defaults() {
        return new CelRuntimeOptions(4096, 1000, 4096);
    }
}
