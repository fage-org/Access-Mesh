package cn.ac.fage.accessmesh.perm.common.cel;

import dev.cel.common.CelAbstractSyntaxTree;
import dev.cel.common.CelFunctionDecl;
import dev.cel.common.CelIssue;
import dev.cel.common.CelOptions;
import dev.cel.common.CelOverloadDecl;
import dev.cel.common.CelValidationException;
import dev.cel.common.CelValidationResult;
import dev.cel.common.ast.CelConstant;
import dev.cel.common.ast.CelExpr;
import dev.cel.common.ast.CelExprVisitor;
import dev.cel.common.ast.CelReference;
import dev.cel.common.types.ListType;
import dev.cel.common.types.MapType;
import dev.cel.common.types.SimpleType;
import dev.cel.compiler.CelCompiler;
import dev.cel.compiler.CelCompilerFactory;
import dev.cel.parser.CelStandardMacro;
import dev.cel.parser.CelUnparser;
import dev.cel.parser.CelUnparserFactory;
import dev.cel.runtime.CelEvaluationException;
import dev.cel.runtime.CelFunctionBinding;
import dev.cel.runtime.CelRuntime;
import dev.cel.runtime.CelRuntimeFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * CEL 共享条件运行时（T-ACCESS-175，重构方案 §7.1）：access-service 与 gateway 同源消费的条件编译与求值入口。
 * <p>
 * 编译 = 校验 + 规范化 + 静态分析：
 * </p>
 * <ul>
 *   <li>校验：表达式非空、码点数不超过上限、AST 节点数不超过上限、结果类型为 bool、只引用
 *       {@link CelConditionVariables#declared()} 内的变量；标准宏只开放 {@code has()}（存在性判定，只作用于
 *       {@code subject.attrs} / {@code resource.attrs} 的键，用来表达「属性存在 / 不存在」），会展开成集合遍历的
 *       exists/all/map/filter 不开放；bytes 字面量不支持（条件变量只有字符串、整数与属性映射，没有 bytes 的取值面）。</li>
 *   <li>规范化：按语法树重新输出规范文本（去多余空白与括号、统一引号与数值字面量形态），语义等价由
 *       「规范化文本再编译后与原表达式同构」兜底，不同构则拒绝——比较不看节点编号，同运算符的
 *       {@code &&}、{@code ||} 链只看操作数序列（{@code a && (b && c)} 与 {@code a && b && c} 同形），
 *       其余每个字段都参与比较。CEL 自带反解析器输出字符串字面量不做转义
 *       （{@code "a\b"} 再解析会变成退格符），这里按遍历顺序对位重新转义。</li>
 *   <li>静态分析：引用的变量全名集合；只引用 {@code request.*} 的条件标记为可下发
 *       （{@code gatewayEvaluable}），网关无需服务端上下文即可本地求值。</li>
 * </ul>
 * <p>
 * 求值一律 fail-closed：变量未绑定、输入畸形、求值异常或结果不是布尔值都按「不通过」处理并给出原因，
 * 不向上抛异常。{@code cidrMatch(ip, cidrList)} 是唯一自定义函数，字节级匹配、无 DNS 解析，
 * 畸形地址与非法网段抛异常，白名单 {@code cidrMatch(...)} 与黑名单 {@code !cidrMatch(...)} 同为不通过。
 * </p>
 * <p>
 * 实例线程安全：编译器、求值器与编译结果均可并发复用；编译缓存读路径无锁（ConcurrentHashMap），
 * 写路径超容量按先入先出淘汰。
 * </p>
 */
public final class CelConditionRuntime {

    private static final String CIDR_MATCH_FUNCTION = "cidrMatch";
    private static final String CIDR_MATCH_OVERLOAD = "cidr_match_string_list";
    private static final String GATEWAY_VARIABLE_PREFIX = "request.";
    /** RE2J 正则指令数上限：防超复杂正则消耗过多 CPU/内存（dev.cel 底层已使用线性时间 RE2J）。 */
    private static final int MAX_REGEX_PROGRAM_SIZE = 500;

    /** CEL 诊断消息的位置前缀（{@code ERROR: <input>:1:16: }），回显给使用者前去掉。 */
    private static final Pattern ISSUE_LOCATION_PREFIX =
        Pattern.compile("^ERROR: <[^>]*>:-?\\d+:\\d+:\\s*");
    /** 诊断消息里与复杂度上限相关的关键字。 */
    private static final String[] COMPLEXITY_MARKERS = {"node limit", "exceeds limit", "recursion limit"};
    /** 诊断消息里回显的表达式出处片段长度上限（码点）。 */
    private static final int SNIPPET_LENGTH = 160;

    private final CelRuntimeOptions options;
    private final CelCompiler compiler;
    private final CelRuntime celRuntime;
    private final CelUnparser unparser;
    /** 编译缓存：键为表达式原文（去首尾空白）或规范化文本，值为编译结果与其求值程序（读无锁）。 */
    private final ConcurrentHashMap<String, Entry> compileCache = new ConcurrentHashMap<>();
    /** 编译缓存淘汰序：仅在写路径加锁维护，容量受 {@code options.compiledCacheSize()} 约束。 */
    private final LinkedHashSet<String> evictionOrder = new LinkedHashSet<>();

    private CelConditionRuntime(CelRuntimeOptions options) {
        this.options = options;
        CelOptions celOptions = CelOptions.current()
            .enableHeterogeneousNumericComparisons(true)
            .maxExpressionCodePointSize(options.maxExpressionLength())
            .maxParseExpressionNodeCount(options.maxAstNodes())
            .maxRegexProgramSize(MAX_REGEX_PROGRAM_SIZE)
            .errorOnIntWrap(true)
            .build();
        this.compiler = CelCompilerFactory.standardCelCompilerBuilder()
            .setOptions(celOptions)
            .setResultType(SimpleType.BOOL)
            // 只开放 has()：展开为存在性测试，不遍历集合；其余标准宏展开成对列表的遍历，不进鉴权求值面
            .setStandardMacros(CelStandardMacro.HAS)
            .addVar(CelConditionVariables.REQUEST_IP, SimpleType.STRING)
            .addVar(CelConditionVariables.REQUEST_DATE, SimpleType.STRING)
            .addVar(CelConditionVariables.REQUEST_TIME, SimpleType.STRING)
            .addVar(CelConditionVariables.REQUEST_HOUR, SimpleType.INT)
            .addVar(CelConditionVariables.REQUEST_DAY_OF_WEEK, SimpleType.INT)
            .addVar(CelConditionVariables.SUBJECT_USER_ID, SimpleType.INT)
            .addVar(CelConditionVariables.SUBJECT_TYPE_CODE, SimpleType.STRING)
            .addVar(CelConditionVariables.SUBJECT_EXTERNAL_ID, SimpleType.STRING)
            .addVar(CelConditionVariables.SUBJECT_ATTRS, MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addVar(CelConditionVariables.RESOURCE_TYPE_CODE, SimpleType.STRING)
            .addVar(CelConditionVariables.RESOURCE_CODE, SimpleType.STRING)
            .addVar(CelConditionVariables.RESOURCE_ATTRS, MapType.create(SimpleType.STRING, SimpleType.DYN))
            .addFunctionDeclarations(CelFunctionDecl.newFunctionDeclaration(
                CIDR_MATCH_FUNCTION,
                CelOverloadDecl.newGlobalOverload(
                    CIDR_MATCH_OVERLOAD, SimpleType.BOOL, SimpleType.STRING, ListType.create(SimpleType.STRING))))
            .build();
        this.celRuntime = CelRuntimeFactory.plannerRuntimeBuilder()
            .setOptions(celOptions)
            .addFunctionBindings(cidrMatchBinding())
            .build();
        this.unparser = CelUnparserFactory.newUnparser();
    }

    /** 创建运行时；参数决定表达式长度/复杂度上限与编译缓存容量。 */
    public static CelConditionRuntime create(CelRuntimeOptions options) {
        return new CelConditionRuntime(Objects.requireNonNull(options, "options"));
    }

    /**
     * 编译条件表达式：校验、规范化、静态分析，结果可缓存复用。
     *
     * @throws CelConditionException 表达式未通过校验（见 {@link CelConditionException.Reason}）
     */
    public CompiledCelCondition compile(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new CelConditionException(CelConditionException.Reason.BLANK, "表达式不能为空");
        }
        int length = expression.codePointCount(0, expression.length());
        if (length > options.maxExpressionLength()) {
            throw new CelConditionException(CelConditionException.Reason.TOO_LONG,
                "表达式长度 " + length + " 超过上限 " + options.maxExpressionLength());
        }
        String cacheKey = expression.strip();
        Entry cached = cacheGet(cacheKey);
        if (cached != null) {
            return cached.condition();
        }
        Entry entry = analyze(expression);
        cachePut(cacheKey, entry);
        // 规范化文本也指向同一编译结果：读路径（已持久化的都是规范化文本）与求值程序查找走缓存
        String normalized = entry.condition().normalizedExpression();
        if (!normalized.equals(cacheKey)) {
            cachePut(normalized, entry);
        }
        return entry.condition();
    }

    /**
     * 求值。变量映射按 {@link CelConditionVariables} 绑定；任何求值失败都不通过，原因见 {@code error}。
     */
    public CelEvaluationOutcome evaluate(CompiledCelCondition condition, Map<String, Object> variables) {
        Objects.requireNonNull(condition, "condition");
        final CelRuntime.Program program;
        try {
            program = programFor(condition);
        } catch (CelConditionException e) {
            return CelEvaluationOutcome.failed("条件不可求值: " + e.getMessage());
        }
        try {
            Object result = program.eval(variables == null ? Map.of() : variables);
            if (result instanceof Boolean passed) {
                return CelEvaluationOutcome.of(passed);
            }
            return CelEvaluationOutcome.failed("条件求值结果不是布尔值: " + result);
        } catch (CelEvaluationException | RuntimeException e) {
            return CelEvaluationOutcome.failed(describe(e));
        }
    }

    /** 求值的布尔形态：条件满足为 true；未通过与求值失败一律 false。 */
    public boolean passes(CompiledCelCondition condition, Map<String, Object> variables) {
        return evaluate(condition, variables).passed();
    }

    private CelRuntime.Program programFor(CompiledCelCondition condition) {
        Entry cached = cacheGet(condition.normalizedExpression());
        if (cached != null && cached.condition().equals(condition)) {
            return cached.program();
        }
        // 缓存未命中（或调用方传入的编译结果不是本实例产出）：按规范化文本重新编译并核对一致
        Entry entry = analyze(condition.normalizedExpression());
        if (!entry.condition().equals(condition)) {
            throw new CelConditionException(CelConditionException.Reason.NOT_NORMALIZABLE,
                "条件与规范化文本不一致: " + condition.normalizedExpression());
        }
        cachePut(condition.normalizedExpression(), entry);
        return entry.program();
    }

    private Entry analyze(String expression) {
        final CelAbstractSyntaxTree ast;
        try {
            CelValidationResult result = compiler.compile(expression);
            if (result.hasError()) {
                throw invalid(result, expression);
            }
            ast = result.getAst();
        } catch (CelValidationException e) {
            throw new CelConditionException(CelConditionException.Reason.INVALID,
                "表达式无效: " + describe(e), e);
        } catch (RuntimeException e) {
            // 解析/类型检查阶段直接抛出的失败（如 AST 节点数超限）：按消息归类，同样不向上抛
            CelConditionException.Reason reason = reasonOf(e.getMessage());
            String head = reason == CelConditionException.Reason.TOO_COMPLEX
                ? "表达式过于复杂（节点数上限 " + options.maxAstNodes() + "）: "
                : "表达式无效: ";
            throw new CelConditionException(reason, head + describe(e) + "; 表达式: " + snippet(expression), e);
        }
        String normalized = normalize(ast, expression);
        CelAbstractSyntaxTree normalizedAst = compileNormalized(normalized, ast);
        Set<String> referenced = referencedVariables(ast);
        CompiledCelCondition condition = new CompiledCelCondition(
            normalized, sha256(normalized), gatewayEvaluable(referenced), referenced);
        try {
            return new Entry(condition, celRuntime.createProgram(normalizedAst));
        } catch (CelEvaluationException e) {
            throw new CelConditionException(CelConditionException.Reason.INVALID,
                "表达式无法规划求值: " + describe(e), e);
        }
    }

    /**
     * 规范化：反解析 + 字符串字面量重新转义；无法逐一对位时按不可规范化拒绝。
     * bytes 字面量先于规范化按无效拒绝——否则会落到「无法规范化」的含糊结论（claude 外评线索实证）。
     */
    private String normalize(CelAbstractSyntaxTree ast, String expression) {
        List<String> constants = new ArrayList<>();
        StringConstantCollector collector = new StringConstantCollector(constants);
        collector.visit(ast);
        if (collector.sawBytes()) {
            throw new CelConditionException(CelConditionException.Reason.INVALID,
                "不支持 bytes 字面量（条件变量只有字符串、整数与属性映射）: " + snippet(expression));
        }
        String unparsed = unparser.unparse(ast);
        String normalized = reescape(unparsed, constants);
        if (normalized == null) {
            throw new CelConditionException(CelConditionException.Reason.NOT_NORMALIZABLE,
                "表达式无法规范化: " + snippet(expression));
        }
        return normalized;
    }

    /**
     * 规范化文本必须与原表达式同构：再编译后语法树结构与节点引用一致，否则拒绝（不得存下语义走样的文本）。
     * 同构比较见 {@link CelAstIsomorphism}；任一侧含无法比较的节点时按不同构处理。
     */
    private CelAbstractSyntaxTree compileNormalized(String normalized, CelAbstractSyntaxTree original) {
        int normalizedLength = normalized.codePointCount(0, normalized.length());
        if (normalizedLength > options.maxExpressionLength()) {
            throw new CelConditionException(CelConditionException.Reason.TOO_LONG,
                "规范化后表达式长度 " + normalizedLength + " 超过上限 " + options.maxExpressionLength());
        }
        try {
            CelValidationResult again = compiler.compile(normalized);
            if (again.hasError()) {
                throw notNormalizable(normalized);
            }
            CelAbstractSyntaxTree normalizedAst = again.getAst();
            if (!CelAstIsomorphism.isomorphic(normalizedAst, original)) {
                throw notNormalizable(normalized);
            }
            return normalizedAst;
        } catch (CelValidationException e) {
            throw notNormalizable(normalized);
        } catch (RuntimeException e) {
            CelConditionException.Reason reason = reasonOf(e.getMessage());
            if (reason == CelConditionException.Reason.TOO_COMPLEX) {
                throw new CelConditionException(reason,
                    "规范化后表达式过于复杂（节点数上限 " + options.maxAstNodes() + "）: " + describe(e), e);
            }
            throw notNormalizable(normalized);
        }
    }

    private static CelConditionException notNormalizable(String normalized) {
        return new CelConditionException(CelConditionException.Reason.NOT_NORMALIZABLE,
            "规范化后的表达式与原表达式不一致: " + snippet(normalized));
    }

    private static CelConditionException invalid(CelValidationResult result, String expression) {
        List<CelIssue> issues = result.getErrors();
        String detail = issues.isEmpty() ? result.getErrorString() : describe(issues.get(0), expression);
        CelConditionException.Reason reason = CelConditionException.Reason.INVALID;
        for (CelIssue issue : issues) {
            reason = reasonOf(reason, issue.getMessage());
        }
        return new CelConditionException(reason, detail);
    }

    /** 按诊断消息归类：命中复杂度上限关键字为 TOO_COMPLEX，否则保持给定归类。 */
    private static CelConditionException.Reason reasonOf(CelConditionException.Reason fallback, String message) {
        for (String marker : COMPLEXITY_MARKERS) {
            if (message != null && message.contains(marker)) {
                return CelConditionException.Reason.TOO_COMPLEX;
            }
        }
        return fallback;
    }

    private static CelConditionException.Reason reasonOf(String message) {
        return reasonOf(CelConditionException.Reason.INVALID, message);
    }

    private static Set<String> referencedVariables(CelAbstractSyntaxTree ast) {
        Set<String> declared = CelConditionVariables.declared();
        // 引用表除变量外还含运算符/函数（名为空串或函数名），只取声明集内的变量
        return ast.getReferenceMap().values().stream()
            .map(CelReference::name)
            .filter(declared::contains)
            .collect(Collectors.toUnmodifiableSet());
    }

    private static boolean gatewayEvaluable(Set<String> referencedVariables) {
        return referencedVariables.stream().allMatch(name -> name.startsWith(GATEWAY_VARIABLE_PREFIX));
    }

    /** 把反解析输出里的字符串字面量逐个替换为重新转义的形态；对位失败返回 null。 */
    private static String reescape(String unparsed, List<String> constants) {
        StringBuilder out = new StringBuilder(unparsed.length() + 16);
        int cursor = 0;
        for (String constant : constants) {
            int quote = unparsed.indexOf('"', cursor);
            if (quote < 0) {
                return null;
            }
            String escaped = quote(constant);
            int nextCursor;
            // dev.cel 当前反解析器原样输出字符串值（不转义）；同时兼容未来版本已转义输出
            if (unparsed.startsWith(constant, quote + 1)
                && quote + 1 + constant.length() < unparsed.length()
                && unparsed.charAt(quote + 1 + constant.length()) == '"') {
                nextCursor = quote + constant.length() + 2;
            } else if (unparsed.startsWith(escaped, quote)) {
                nextCursor = quote + escaped.length();
            } else {
                return null;
            }
            out.append(unparsed, cursor, quote).append(escaped);
            cursor = nextCursor;
        }
        if (unparsed.indexOf('"', cursor) >= 0) {
            return null;
        }
        return out.append(unparsed, cursor, unparsed.length()).toString();
    }

    /** CEL 双引号字符串字面量：转义引号、反斜杠与控制字符，其余字符（含中文与 emoji）原样。 */
    private static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        value.codePoints().forEach(codePoint -> {
            switch (codePoint) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (codePoint < 0x20 || codePoint == 0x7F) {
                        out.append(String.format("\\u%04X", codePoint));
                    } else {
                        out.appendCodePoint(codePoint);
                    }
                }
            }
        });
        return out.append('"').toString();
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 诊断消息：去掉 CEL 位置前缀，补行列与表达式出处片段。 */
    private static String describe(CelIssue issue, String expression) {
        StringBuilder out = new StringBuilder(
            ISSUE_LOCATION_PREFIX.matcher(issue.getMessage()).replaceFirst("").strip());
        int line = issue.getSourceLocation().getLine();
        if (line > 0) {
            String[] lines = expression.split("\n", -1);
            out.append("（第 ").append(line).append(" 行第 ").append(issue.getSourceLocation().getColumn() + 1)
                .append(" 列）");
            if (line <= lines.length) {
                out.append("; 出处: ").append(snippet(lines[line - 1].strip()));
            }
        } else {
            out.append("; 表达式: ").append(snippet(expression));
        }
        return out.toString();
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    private static String snippet(String text) {
        int length = text.codePointCount(0, text.length());
        if (length <= SNIPPET_LENGTH) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, SNIPPET_LENGTH)) + "…";
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CelFunctionBinding cidrMatchBinding() {
        return CelFunctionBinding.from(CIDR_MATCH_OVERLOAD, String.class, List.class,
            (String ip, List cidrs) -> CidrMatch.matches(ip, cidrs));
    }

    private Entry cacheGet(String key) {
        return compileCache.get(key);
    }

    private void cachePut(String key, Entry entry) {
        synchronized (evictionOrder) {
            compileCache.put(key, entry);
            evictionOrder.remove(key);
            evictionOrder.add(key);
            while (evictionOrder.size() > options.compiledCacheSize()) {
                Iterator<String> it = evictionOrder.iterator();
                String oldest = it.next();
                it.remove();
                compileCache.remove(oldest);
            }
        }
    }

    /** 编译结果及其求值程序。 */
    private record Entry(CompiledCelCondition condition, CelRuntime.Program program) {
    }

    /**
     * 按遍历顺序收集字符串字面量的值（与反解析器的输出顺序一致，用于逐一对位转义）；
     * 同时记录是否出现 bytes 字面量。
     */
    private static final class StringConstantCollector extends CelExprVisitor {

        private final List<String> constants;
        private boolean sawBytes;

        private StringConstantCollector(List<String> constants) {
            this.constants = constants;
        }

        @Override
        protected void visit(CelExpr expr, CelConstant constant) {
            if (constant.getKind() == CelConstant.Kind.STRING_VALUE) {
                constants.add(constant.stringValue());
            } else if (constant.getKind() == CelConstant.Kind.BYTES_VALUE) {
                sawBytes = true;
            }
        }

        boolean sawBytes() {
            return sawBytes;
        }

        @Override
        protected void visit(CelExpr expr, CelExpr.CelSelect select) {
            super.visit(expr, select);
        }

        @Override
        protected void visit(CelExpr expr, CelExpr.CelCall call) {
            super.visit(expr, call);
        }

        @Override
        protected void visit(CelExpr expr, CelExpr.CelList list) {
            super.visit(expr, list);
        }

        @Override
        protected void visit(CelExpr expr, CelExpr.CelMap map) {
            super.visit(expr, map);
        }
    }
}
