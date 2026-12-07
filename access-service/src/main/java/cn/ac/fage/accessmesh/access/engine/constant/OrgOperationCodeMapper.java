package cn.ac.fage.accessmesh.access.engine.constant;

/**
 * orgType → 操作码声明式映射（单一事实源）。
 * <p>
 * 将 {@code SysOrg.orgType} 到 {@link OperationCode} 的分发关系集中到一处，
 * 避免在 OrgAppServiceImpl / UserOrgAppServiceImpl 中散落 if-else 分支。
 * orgType 为强约束整数两值（{@code sys_org.org_type SMALLINT NOT NULL CHECK (org_type IN (1, 2))}，
 * T-ACCESS-170）：{@value #ORG}=普通组织、{@value #POSITION}=岗位；接口线格式同为 Integer（T-API-011）。
 *
 * <h3>映射总览</h3>
 * <table border="1" cellpadding="4">
 *   <tr><th>orgType</th><th>含义</th><th>CREATE</th><th>UPDATE</th><th>DELETE</th><th>VIEW</th><th>成员关系</th></tr>
 *   <tr><td>1</td><td>普通组织</td><td>CREATE</td><td>UPDATE</td><td>DELETE</td><td>VIEW</td><td>MANAGE_MEMBER</td></tr>
 *   <tr><td>2</td><td>岗位</td><td>CREATE_POSITION</td><td>UPDATE_POSITION</td><td>DELETE_POSITION</td><td>VIEW_POSITION</td><td>ASSIGN_POSITION_USER</td></tr>
 * </table>
 *
 * <p>
 * v1.4 起普通组织的成员关系从 UPDATE 拆出 MANAGE_MEMBER，与岗位的 ASSIGN_POSITION_USER 同构，
 * 实现「编辑组织节点」与「管理组织成员」的独立配权。
 * 同版本 VIEW 类操作码细化到资源类型并区分岗位（VIEW_POSITION），
 * 实现「看普通组织 ≠ 看岗位」独立配权。
 * <p>
 * 详见 docs/design/org-user-permission-contract.md §4 D 区与 §5 备注⁴。
 */
public final class OrgOperationCodeMapper {

    /** 普通组织 orgType 值 */
    public static final int ORG = 1;
    /** 岗位 orgType 值 */
    public static final int POSITION = 2;

    /**
     * orgType 是否为岗位。全仓该判定的唯一入口（T-API-011 拍板：字面量收敛，值域将来变动单点改）。
     *
     * @param orgType sys_org.org_type 值，可为 null（按普通组织处理）
     */
    public static boolean isPositionOrg(Integer orgType) {
        return orgType != null && orgType == POSITION;
    }

    /**
     * 根据 orgType 解析组织 CRUD/VIEW 操作码。
     * <p>
     * 岗位（orgType=2）返回精化操作码（如 CREATE_POSITION / VIEW_POSITION），
     * 普通组织返回标准操作码（如 CREATE / VIEW）。
     *
     * @param orgType       sys_org.org_type 值，可为 null（按普通组织处理）
     * @param baseOperation 基础操作码（CREATE / UPDATE / DELETE / VIEW）
     * @return 对应 orgType 的操作码
     */
    public static String resolve(Integer orgType, String baseOperation) {
        if (!isPositionOrg(orgType)) {
            return baseOperation;
        }
        return switch (baseOperation) {
            case OperationCode.CREATE -> OperationCode.CREATE_POSITION;
            case OperationCode.UPDATE -> OperationCode.UPDATE_POSITION;
            case OperationCode.DELETE -> OperationCode.DELETE_POSITION;
            case OperationCode.VIEW -> OperationCode.VIEW_POSITION;
            default -> baseOperation;
        };
    }

    /**
     * 根据 orgType 解析成员关系操作码（UserOrgAppServiceImpl 使用）。
     * <p>
     * 与 {@link #resolve} 的区别：成员关系（添加/移除成员、设主）走独立操作码——
     * 普通组织 → MANAGE_MEMBER，岗位 → ASSIGN_POSITION_USER；
     * 与组织节点本身的 UPDATE（编辑名称/移动/启停）解耦，便于独立配权。
     *
     * @param orgType       sys_org.org_type 值，可为 null（按普通组织处理）
     * @param baseOperation 基础操作码（目前仅 UPDATE 有区分，其他透明回退到 {@link #resolve}）
     * @return 对应 orgType 的成员关系操作码
     */
    public static String resolveForUserOrg(Integer orgType, String baseOperation) {
        if (OperationCode.UPDATE.equals(baseOperation)) {
            return isPositionOrg(orgType) ? OperationCode.ASSIGN_POSITION_USER : OperationCode.MANAGE_MEMBER;
        }
        return resolve(orgType, baseOperation);
    }

    private OrgOperationCodeMapper() {}
}
