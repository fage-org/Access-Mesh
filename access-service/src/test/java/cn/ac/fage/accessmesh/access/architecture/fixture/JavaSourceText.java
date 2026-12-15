package cn.ac.fage.accessmesh.access.architecture.fixture;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 架构扫描用的 Java 源码词法处理：按「字符字面量、字符串字面量、块注释、行注释」一次扫完。
 * 字面量里的 {@code /*} 与 {@code //} 不是注释（例如 {@code "/oauth2/**"} 与 URL），注释里的代码不是源码。
 * <p>
 * 字符串字面量的匹配写成「非引号非反斜杠字符序列（转义 + 同样的序列）*」：普通字符由字符类一次吃掉，
 * 正则引擎不逐字符递归，长字面量不会撑爆线程栈。
 * </p>
 */
public final class JavaSourceText {

    /** 字符串字面量（含界定引号），用于在已剥离注释的源码上逐个取字面量。 */
    public static final Pattern STRING_LITERAL = Pattern.compile("\"[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*\"");

    private static final Pattern TOKEN = Pattern.compile(
            "'(?:[^'\\\\]|\\\\.)'"                     // 字符字面量
            + "|\"[^\"\\\\]*(?:\\\\.[^\"\\\\]*)*\""    // 字符串字面量
            + "|(?s)/\\*.*?\\*/"                       // 块注释
            + "|//[^\\r\\n]*");                        // 行注释

    private JavaSourceText() {
    }

    /** 剥离注释后的源码：注释换成一个空格，字面量原样保留。 */
    public static String withoutComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        Matcher token = TOKEN.matcher(source);
        int copied = 0;
        while (token.find()) {
            out.append(source, copied, token.start());
            out.append(token.group().startsWith("/") ? " " : token.group());
            copied = token.end();
        }
        out.append(source, copied, source.length());
        return out.toString();
    }

    /** 源码里的字符串字面量（含界定引号），按出现顺序。 */
    public static List<String> stringLiterals(String source) {
        List<String> literals = new ArrayList<>();
        Matcher token = TOKEN.matcher(source);
        while (token.find()) {
            if (token.group().startsWith("\"")) {
                literals.add(token.group());
            }
        }
        return literals;
    }
}
