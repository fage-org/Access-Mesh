package cn.ac.fage.accessmesh.access.engine.kernel;

/**
 * 有效操作投影的一行：一条授权事实经操作目录的传递闭包展开后，覆盖到的一个操作。
 * <p>
 * 保留真实授权引用，不把不同角色、条件或父绑定的授权合成一行。{@code operationPermissionId}
 * 与 {@code grantedOperationCode} 是授权行直接授予的操作；{@code operationCode} 与
 * {@code coveredOperationId} 是它传递覆盖到的操作（可以就是自身）。覆盖判定应比较
 * {@code grantedOperationCode} 与 {@code operationCode}，不能只看 {@code derivation}：
 * {@code OPERATION_COVERAGE} 只标在源资源自身的覆盖行上，父/子展示行保留 PARENT/CHILD。
 * </p>
 */
public record EffectiveOperationEntry(Long sourcePermissionId, Long sourceRoleId, Long displayedEntityId,
                                      PresentationEntry.Derivation derivation, Integer resourceType,
                                      Long operationPermissionId, String grantedOperationCode,
                                      String operationCode, Long coveredOperationId) {
}
