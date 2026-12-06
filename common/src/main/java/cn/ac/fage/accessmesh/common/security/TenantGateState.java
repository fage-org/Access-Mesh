package cn.ac.fage.accessmesh.common.security;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 租户生命周期门禁；未知状态不得授予访问。
 * <p>
 * 线格式 {@code {status}|{session_epoch}|{gate_revision}}：ENABLED / DISABLED 是数据库已提交事实；
 * BLOCKED 是状态变更在租户行锁内写入的预阻断记录。键缺失或格式非法一律按 UNAVAILABLE 处理，
 * 这两种状态与 BLOCKED 都要求读路径回源数据库事实，不得据以放行。
 * </p>
 */
public record TenantGateState(Status status, long sessionEpoch, long gateRevision) {
    public enum Status { ENABLED, DISABLED, BLOCKED, UNAVAILABLE }

    private static final Pattern POSITIVE_DECIMAL = Pattern.compile("[1-9][0-9]*");

    public TenantGateState {
        Objects.requireNonNull(status, "status");
        if (status == Status.UNAVAILABLE ? sessionEpoch != 0 || gateRevision != 0
            : sessionEpoch <= 0 || gateRevision <= 0) {
            throw new IllegalArgumentException("invalid tenant gate state");
        }
    }

    public static TenantGateState fromWire(String wire) {
        if (wire != null) {
            String[] parts = wire.split("\\|", -1);
            Status status = switch (parts[0]) {
                case "ENABLED" -> Status.ENABLED;
                case "DISABLED" -> Status.DISABLED;
                case "BLOCKED" -> Status.BLOCKED;
                default -> Status.UNAVAILABLE;
            };
            if (parts.length == 3 && status != Status.UNAVAILABLE
                && POSITIVE_DECIMAL.matcher(parts[1]).matches()
                && POSITIVE_DECIMAL.matcher(parts[2]).matches()) {
                try {
                    return new TenantGateState(status, Long.parseLong(parts[1]), Long.parseLong(parts[2]));
                } catch (NumberFormatException ignored) {
                    // 溢出的代次不是可信门禁状态。
                }
            }
        }
        return unavailable();
    }

    public static TenantGateState unavailable() {
        return new TenantGateState(Status.UNAVAILABLE, 0, 0);
    }

    /** 键缺失、格式非法或处于预阻断：读路径必须回源数据库事实。 */
    public boolean needsResolve() {
        return status == Status.UNAVAILABLE || status == Status.BLOCKED;
    }

    public boolean permitsService() {
        return status == Status.ENABLED;
    }

    public boolean permitsSession(long expectedEpoch) {
        return permitsService() && sessionEpoch == expectedEpoch;
    }
}
