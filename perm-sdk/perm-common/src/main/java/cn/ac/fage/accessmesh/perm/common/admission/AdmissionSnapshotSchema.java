package cn.ac.fage.accessmesh.perm.common.admission;

/**
 * 准入快照协议版本（T-ACCESS-181）。
 * <p>
 * 准入快照自第 4 版起拆为服务路由表与用户准入候选两条消息，两条消息带同一个版本号。版本号沿拆分前的
 * 编号序列续排：1 至 3 是已退役的合并快照（1＝初始、2＝内联条件过渡、3＝显式条件身份），编号不复用。
 * 消费方遇到未知版本按配置故障处理，不猜测载荷含义。
 * </p>
 */
public final class AdmissionSnapshotSchema {

    /** 当前协议版本；两层快照消息同为该值。 */
    public static final int CURRENT_SCHEMA_VERSION = 4;

    private AdmissionSnapshotSchema() {
    }

    /** 消费方能否识别该版本。 */
    public static boolean isKnown(int schemaVersion) {
        return schemaVersion == CURRENT_SCHEMA_VERSION;
    }
}
