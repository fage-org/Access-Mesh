package cn.ac.fage.accessmesh.access.auth.oauth2;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * 协议层的客户端密钥比对（T-ACCESS-183）。{@code sys_oauth2_client.client_secret} 存的是不带 {@code {bcrypt}}
 * 前缀的裸 BCrypt 哈希（管理入口写入），框架默认的委托式编码器对没有前缀的值一律判不匹配，所以这里按
 * 裸 BCrypt 比对。协议层只读不写：永不报告「需要升级编码」，否则框架会回调
 * {@code RegisteredClientRepository.save} 回写哈希，而本服务的客户端仓库不支持协议层写入。
 */
final class ClientSecretPasswordEncoder implements PasswordEncoder {

    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();

    @Override
    public String encode(CharSequence rawSecret) {
        return this.bcrypt.encode(rawSecret);
    }

    @Override
    public boolean matches(CharSequence rawSecret, String storedSecret) {
        return rawSecret != null && storedSecret != null && storedSecret.startsWith("$2")
                && this.bcrypt.matches(rawSecret, storedSecret);
    }

    @Override
    public boolean upgradeEncoding(String encodedSecret) {
        return false;
    }
}
