package cn.ac.fage.accessmesh.perm.common.admission;

/**
 * 准入路由的路径模式不是受支持的形态（{@link AdmissionRouteTable#supports}）。
 * <p>
 * 保存入口把它转成业务拒绝（映射配置故障），路由表构建把它转成配置故障信封；两处都不猜测模式意图。
 * 路径模式是管理员或接入方登记的配置，不是终端用户输入，异常文案可以带上它。
 * </p>
 */
public class AdmissionRoutePatternException extends IllegalArgumentException {

    private final String pathPattern;

    public AdmissionRoutePatternException(String pathPattern) {
        super("admission route path pattern must be an exact path or end with /**: " + pathPattern);
        this.pathPattern = pathPattern;
    }

    public String pathPattern() {
        return pathPattern;
    }
}
