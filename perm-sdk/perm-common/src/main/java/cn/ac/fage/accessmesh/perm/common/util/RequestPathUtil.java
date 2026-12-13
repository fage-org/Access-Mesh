package cn.ac.fage.accessmesh.perm.common.util;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 请求路径规范化唯一入口（T-ACCESS-180）。
 * <p>
 * Gateway 与全部下游服务对各自的<b>原始请求路径</b>（未解码的路径串）调用同一函数，得到同一个
 * 规范化路径：Gateway 用它做白名单／透传／路由匹配并写入内部身份凭证的签名域，下游用它重建
 * 签名域后验签。两侧实现不同源会出现「网关匹配 A 路径、下游按 B 路径验签」的分裂，所以本类
 * 是全仓唯一实现，不得另有第二份路径归一化逻辑参与签名域或安全匹配。
 * </p>
 * <p>
 * 规则（顺序即执行顺序）：
 * </p>
 * <ol>
 *   <li>空值或空串视为根路径 {@code /}；从首个 {@code ?} 或 {@code #} 起截断（查询串与片段不属于路径），截断后为空的同样是根路径。</li>
 *   <li>必须以 {@code /} 开头，否则非法。</li>
 *   <li>按原始 {@code /} 切段；每段从首个原始 {@code ;} 起是矩阵参数，整段参数丢弃（与 Servlet 容器、
 *       Spring 路径匹配「先按原始分号切参数、再段内解码」的次序一致——{@code %3B} 解码出的分号是数据，不是参数分隔符）。</li>
 *   <li>段内只解码非保留字符（{@code A-Z a-z 0-9 - . _ ~}）；其余字符无论来自转义还是原文，一律输出为大写十六进制的
 *       百分号转义。于是 {@code %2F}、{@code %3B} 不会升格为分隔符，结果为纯 ASCII 且不含 {@code /} 之外的结构性字符。</li>
 *   <li>解码出的字节必须是严格合法的 UTF-8，百分号转义必须恰好两位 ASCII 十六进制；否则非法。</li>
 *   <li>空段（重复斜杠、尾斜杠）与当前目录段 {@code .} 丢弃；段为 {@code ..} 即路径穿越，非法。</li>
 * </ol>
 * <p>
 * 非法输入抛 {@link IllegalArgumentException}，异常文案不带原始路径（原始路径由请求方控制，不进日志）。
 * 调用方对非法路径一律拒绝：Gateway 直接回 HTTP 400，下游验签失败。
 * </p>
 */
public final class RequestPathUtil {

    private static final char SEGMENT_SEPARATOR = '/';
    private static final char PARAMETER_SEPARATOR = ';';

    private RequestPathUtil() {
    }

    /**
     * 把原始请求路径归一为规范形式。
     *
     * @param rawPath 未解码的原始路径（可带查询串或片段），如 Gateway 的 {@code request.getURI().getRawPath()}
     *                或 Servlet 的 {@code request.getRequestURI()}
     * @return 规范化路径，恒非空且以 {@code /} 开头
     * @throws IllegalArgumentException 路径不以 {@code /} 开头、含 {@code ..} 穿越段，或转义／编码非法
     */
    public static String normalizedPath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        String path = rawPath.substring(0, queryOrFragmentStart(rawPath));
        if (path.isEmpty()) {
            // 只有查询串或片段的输入：路径部分为空，与空串同样按根路径处理
            return "/";
        }
        if (path.charAt(0) != SEGMENT_SEPARATOR) {
            throw new IllegalArgumentException("request path must be absolute");
        }
        List<String> segments = new ArrayList<>();
        int start = 0;
        while (start < path.length()) {
            int end = path.indexOf(SEGMENT_SEPARATOR, start);
            if (end < 0) {
                end = path.length();
            }
            String segment = path.substring(start, end);
            int parameters = segment.indexOf(PARAMETER_SEPARATOR);
            if (parameters >= 0) {
                segment = segment.substring(0, parameters);
            }
            if (!segment.isEmpty()) {
                String canonical = canonicalSegment(segment);
                if (!".".equals(canonical)) {
                    segments.add(canonical);
                }
            }
            start = end + 1;
        }
        return segments.isEmpty() ? "/" : "/" + String.join("/", segments);
    }

    private static int queryOrFragmentStart(String rawPath) {
        int query = rawPath.indexOf('?');
        int fragment = rawPath.indexOf('#');
        if (query < 0) {
            return fragment < 0 ? rawPath.length() : fragment;
        }
        return fragment < 0 ? query : Math.min(query, fragment);
    }

    /** 单段归一：严格解码为字节，再按「非保留字符原样、其余转义」重新编码；整段解码为 {@code ..} 即穿越。 */
    private static String canonicalSegment(String rawSegment) {
        String text = strictUtf8(percentDecode(rawSegment));
        StringBuilder canonical = new StringBuilder(text.length());
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            if (isUnreserved(codePoint)) {
                canonical.appendCodePoint(codePoint);
            } else {
                for (byte octet : new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8)) {
                    appendEscape(canonical, octet);
                }
            }
            offset += Character.charCount(codePoint);
        }
        if (canonical.length() == 2 && canonical.charAt(0) == '.' && canonical.charAt(1) == '.') {
            throw new IllegalArgumentException("request path contains a dot-dot segment");
        }
        return canonical.toString();
    }

    /** 原文按 UTF-8 取字节，{@code %XX}（两位 ASCII 十六进制）取单字节；原文里的孤立代理项同样非法。 */
    private static byte[] percentDecode(String rawSegment) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(rawSegment.length());
        StringBuilder plain = new StringBuilder(rawSegment.length());
        for (int index = 0; index < rawSegment.length(); index++) {
            char current = rawSegment.charAt(index);
            if (current != '%') {
                plain.append(current);
                continue;
            }
            flushPlain(bytes, plain);
            if (index + 2 >= rawSegment.length()) {
                throw new IllegalArgumentException("request path contains a malformed percent-escape");
            }
            int high = hexDigit(rawSegment.charAt(index + 1));
            int low = hexDigit(rawSegment.charAt(index + 2));
            if (high < 0 || low < 0) {
                throw new IllegalArgumentException("request path contains a malformed percent-escape");
            }
            bytes.write((high << 4) | low);
            index += 2;
        }
        flushPlain(bytes, plain);
        return bytes.toByteArray();
    }

    private static void flushPlain(ByteArrayOutputStream bytes, StringBuilder plain) {
        if (plain.length() == 0) {
            return;
        }
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(plain));
            bytes.write(encoded.array(), 0, encoded.remaining());
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("request path contains an unencodable character", e);
        }
        plain.setLength(0);
    }

    private static String strictUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("request path contains malformed percent-encoding", e);
        }
    }

    /** 仅接受 ASCII 十六进制位；{@link Character#digit} 会接受全角等 Unicode 数字，不能用于路径语法。 */
    private static int hexDigit(char value) {
        if (value >= '0' && value <= '9') {
            return value - '0';
        }
        if (value >= 'a' && value <= 'f') {
            return value - 'a' + 10;
        }
        if (value >= 'A' && value <= 'F') {
            return value - 'A' + 10;
        }
        return -1;
    }

    private static boolean isUnreserved(int codePoint) {
        return (codePoint >= 'A' && codePoint <= 'Z')
            || (codePoint >= 'a' && codePoint <= 'z')
            || (codePoint >= '0' && codePoint <= '9')
            || codePoint == '-' || codePoint == '.' || codePoint == '_' || codePoint == '~';
    }

    private static void appendEscape(StringBuilder target, int octet) {
        target.append('%').append("0123456789ABCDEF".charAt((octet >>> 4) & 0xF))
            .append("0123456789ABCDEF".charAt(octet & 0xF));
    }
}
