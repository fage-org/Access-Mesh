package cn.ac.fage.accessmesh.perm.common.cel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 纯字节级 IP/CIDR 匹配（{@code cidrMatch(ip, cidrList)} 自定义函数的实现，T-ACCESS-175
 * 自 {@code ConditionEvalUtils} 平移，T-PERM-109 语义不变）。
 * <p>
 * 全程无 {@code InetAddress}/DNS 副作用：校验与匹配共用同一套字面量解析器，不存在「校验放行而解析拒绝」
 * 的落差面。{@link #matches} 对畸形客户端 IP 与任一非法网段一律抛
 * {@link IllegalArgumentException}——判定器把异常按求值失败处理，白名单
 * {@code cidrMatch(...)} 与黑名单 {@code !cidrMatch(...)} 同为 fail-closed（返回 false 会在取反后放行）。
 * </p>
 */
final class CidrMatch {

    private CidrMatch() {
    }

    /** 解析后的网段：地址字节与有效前缀长度（无前缀的单地址 prefixLength 为 -1）。 */
    private record Network(byte[] address, int prefixLength) {
        boolean hasPrefix() {
            return prefixLength >= 0;
        }
    }

    /**
     * 客户端 IP 是否命中任一网段。
     *
     * @throws IllegalArgumentException 客户端 IP 为空或不是裸地址字面量，或名单含任一非法网段
     */
    static boolean matches(String ip, List<?> cidrs) {
        byte[] client = parseClientIp(ip);
        if (cidrs == null || cidrs.isEmpty()) {
            return false;
        }
        // 先全量校验再匹配：任一非法项令整个条件不满足，合法项命中不得短路遮蔽后面的非法项
        List<Network> networks = new ArrayList<>(cidrs.size());
        for (Object cidr : cidrs) {
            networks.add(parseCidr(String.valueOf(cidr)));
        }
        for (Network network : networks) {
            if (matches(client, network)) {
                return true;
            }
        }
        return false;
    }

    /** CIDR 参数形态校验：IPv4/IPv6 字面量，或 {@code 字面量/前缀}（前缀 1-3 位 ASCII 数字且不超过地址族位数）。 */
    static boolean isValid(String cidr) {
        try {
            parseCidr(cidr);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /** 单个网段的匹配判定；任一侧非法返回 false（供诊断与测试，判定面一律经 {@link #matches}）。 */
    static boolean ipMatchesCidr(String ip, String cidr) {
        final byte[] client;
        final Network network;
        try {
            client = parseClientIp(ip);
            network = parseCidr(cidr);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        return matches(client, network);
    }

    private static byte[] parseClientIp(String ip) {
        // 客户端地址不携带前缀、zone 或端口：只接受裸字面量
        byte[] address = ip == null ? null : parseNumericAddress(ip);
        if (address == null) {
            throw new IllegalArgumentException("malformed client ip: " + ip);
        }
        return address;
    }

    private static Network parseCidr(String cidr) {
        if (cidr == null || cidr.isBlank()) {
            throw new IllegalArgumentException("invalid cidr: " + cidr);
        }
        int slash = cidr.indexOf('/');
        String literal = slash < 0 ? cidr : cidr.substring(0, slash);
        byte[] address = parseNumericAddress(literal);
        if (address == null) {
            throw new IllegalArgumentException("invalid cidr: " + cidr);
        }
        if (slash < 0) {
            return new Network(address, -1);
        }
        String prefix = cidr.substring(slash + 1);
        int familyBits = address.length * 8;
        if (!isAsciiDigits(prefix) || prefix.length() > 3 || Integer.parseInt(prefix) > familyBits) {
            throw new IllegalArgumentException("invalid cidr prefix: " + cidr);
        }
        return new Network(address, Integer.parseInt(prefix));
    }

    private static boolean matches(byte[] client, Network network) {
        byte[] networkAddress = network.address();
        if (!network.hasPrefix()) {
            // 无前缀单地址：字节等值——压缩/全写同址等价，mapped↔v4 归一
            return bytesEqualNormalized(client, networkAddress);
        }
        int prefixLength = network.prefixLength();
        if (client.length != networkAddress.length) {
            // 跨族仅 IPv4-mapped↔IPv4 归一后可比：纯 v6 × v4 不匹配
            byte[] clientV4 = embeddedIpv4OrSelf(client);
            byte[] networkV4 = embeddedIpv4OrSelf(networkAddress);
            if (clientV4 == null || networkV4 == null) {
                return false;
            }
            if (networkAddress.length == 16) {
                prefixLength = Math.max(0, prefixLength - 96);
            }
            client = clientV4;
            networkAddress = networkV4;
        }
        for (int i = 0; i < prefixLength; i++) {
            int byteIndex = i / 8;
            int bitIndex = 7 - (i % 8);
            if (((client[byteIndex] >> bitIndex) & 1) != ((networkAddress[byteIndex] >> bitIndex) & 1)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiDigits(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * 数值地址字面量解析（纯结构）：IPv4 = 严格点分四段（每段 1-3 位 ASCII 数字且 0-255）→ byte[4]；
     * IPv6 = 结构合法字面量（{@link #parseIpv6}）→ byte[16]；zone（%scope）一律拒绝。非法返回 null。
     */
    private static byte[] parseNumericAddress(String literal) {
        if (literal == null || literal.isEmpty() || literal.indexOf('%') >= 0) {
            return null;
        }
        if (literal.indexOf(':') >= 0) {
            return parseIpv6(literal);
        }
        return parseIpv4(literal);
    }

    private static byte[] parseIpv4(String literal) {
        String[] octets = literal.split("\\.", -1);
        if (octets.length != 4) {
            return null;
        }
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String octet = octets[i];
            if (octet.isEmpty() || octet.length() > 3 || !isAsciiDigits(octet)
                || Integer.parseInt(octet) > 255) {
                return null;
            }
            bytes[i] = (byte) Integer.parseInt(octet);
        }
        return bytes;
    }

    /**
     * IPv6 数值解析（纯结构）：每组 1-4 位 ASCII 十六进制；IPv4 点分尾仅允许作为整地址末组（计 2 组）；
     * 恰含一个 {@code ::} 压缩且两侧组数之和 ≤ 7，无压缩则恰 8 组；空组、重复压缩、超界组数均拒绝。
     * 返回 16 字节网络序，非法 null。
     */
    private static byte[] parseIpv6(String literal) {
        int compressIndex = literal.indexOf("::");
        if (compressIndex >= 0 && literal.indexOf("::", compressIndex + 1) >= 0) {
            return null;
        }
        // 无压缩：单侧即整地址，末组 v4 尾合法；有压缩：左侧任何 v4 尾都不在地址末位，拒绝
        int[] leftGroups = parseIpv6Side(
            compressIndex >= 0 ? literal.substring(0, compressIndex) : literal, compressIndex < 0);
        if (leftGroups == null) {
            return null;
        }
        int[] rightGroups = compressIndex >= 0
            ? parseIpv6Side(literal.substring(compressIndex + 2), true)
            : null;
        if (compressIndex >= 0 && rightGroups == null) {
            // 压缩右侧解析失败（超界组/非法 v4 尾）立即拒绝：parseIpv6Side 对非法输入返回 null，
            // 按 0 组放行会在游标计算处解引用抛 NPE
            return null;
        }
        int groupCount = leftGroups.length + (rightGroups == null ? 0 : rightGroups.length);
        if (compressIndex < 0) {
            if (groupCount != 8) {
                return null;
            }
        } else if (groupCount > 7) {
            return null;
        }
        byte[] bytes = new byte[16];
        int cursor = 0;
        for (int group : leftGroups) {
            bytes[cursor++] = (byte) (group >> 8);
            bytes[cursor++] = (byte) group;
        }
        if (compressIndex >= 0) {
            cursor = 16 - (rightGroups.length * 2);
        }
        for (int group : rightGroups == null ? new int[0] : rightGroups) {
            bytes[cursor++] = (byte) (group >> 8);
            bytes[cursor++] = (byte) group;
        }
        return bytes;
    }

    /**
     * 冒号侧组解析：空串=0 组；每组 1-4 位十六进制；v4 点分尾（计 2 组）仅在
     * {@code allowV4Tail}（=该侧为整地址末侧）且为本侧末组时接受；空组/违规组返回 null。
     */
    private static int[] parseIpv6Side(String side, boolean allowV4Tail) {
        if (side.isEmpty()) {
            return new int[0];
        }
        String[] parts = side.split(":", -1);
        int[] groups = new int[parts.length + 1];
        int count = 0;
        for (int i = 0; i < parts.length; i++) {
            String group = parts[i];
            if (group.isEmpty()) {
                return null;
            }
            if (group.indexOf('.') >= 0) {
                if (!allowV4Tail || i != parts.length - 1) {
                    return null;
                }
                byte[] v4 = parseIpv4(group);
                if (v4 == null) {
                    return null;
                }
                groups[count++] = ((v4[0] & 0xFF) << 8) | (v4[1] & 0xFF);
                groups[count++] = ((v4[2] & 0xFF) << 8) | (v4[3] & 0xFF);
            } else {
                if (group.length() > 4) {
                    return null;
                }
                int value = 0;
                for (int j = 0; j < group.length(); j++) {
                    int digit = Character.digit(group.charAt(j), 16);
                    if (digit < 0) {
                        return null;
                    }
                    value = (value << 4) | digit;
                }
                groups[count++] = value;
            }
        }
        return Arrays.copyOf(groups, count);
    }

    /** IPv4-mapped IPv6（前 80 位 0 + ffff 段）取内嵌 IPv4 字节；已是 IPv4 原样返回；其余 IPv6 返回 null。 */
    private static byte[] embeddedIpv4OrSelf(byte[] addressBytes) {
        if (addressBytes.length == 4) {
            return addressBytes;
        }
        for (int i = 0; i < 10; i++) {
            if (addressBytes[i] != 0) {
                return null;
            }
        }
        if (addressBytes[10] != (byte) 0xFF || addressBytes[11] != (byte) 0xFF) {
            return null;
        }
        return Arrays.copyOfRange(addressBytes, 12, 16);
    }

    /** 归一后字节等值：同长直接比较；mapped 16B 与 v4 4B 经内嵌归一后比较。 */
    private static boolean bytesEqualNormalized(byte[] left, byte[] right) {
        if (left.length == right.length) {
            return Arrays.equals(left, right);
        }
        byte[] leftV4 = embeddedIpv4OrSelf(left);
        byte[] rightV4 = embeddedIpv4OrSelf(right);
        return leftV4 != null && rightV4 != null && Arrays.equals(leftV4, rightV4);
    }
}
