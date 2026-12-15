package cn.ac.fage.accessmesh.access.auth.oauth2;

/**
 * 授权事实的当前状态无法判定（T-ACCESS-183）：核对所依赖的撤销黑名单读不到可信结果。
 * 调用方必须拒绝，不得按「未撤销」放行。
 */
public final class OAuth2StateUnavailableException extends RuntimeException {

    public OAuth2StateUnavailableException(Throwable cause) {
        super("授权状态暂时无法判定", cause);
    }
}
