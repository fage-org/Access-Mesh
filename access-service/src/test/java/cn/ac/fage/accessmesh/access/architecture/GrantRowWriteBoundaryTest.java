package cn.ac.fage.accessmesh.access.architecture;

import org.apache.ibatis.builder.xml.XMLMapperEntityResolver;
import org.apache.ibatis.parsing.XPathParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 授权行写入口边界（T-ACCESS-171，重构方案 §6.1）：{@code role_resource_permission} 的行写入只允许
 * 出现在三个与授权版本联动的类内——授权计划（apply-grant-plan 条件递增、seedGrants 递增）、
 * 自动授权物化（recompute 对变更角色递增）与授权事实门面（软删时按归属角色递增）。
 * <p>
 * 新增第四个直写方而不接入版本递增，授权页会基于陈旧版本静默覆写他人的授权变更；本断言在
 * 评审前拦住这类回流。扫描面（源码文本，注释已剥离）：以 {@code RoleResourcePermissionMapper}
 * 或 {@code BaseMapper<RoleResourcePermission>} 声明的变量上的方法调用、Chain API、Java 字符串
 * 字面量内的写 SQL，以及全部 mapper XML 的写语句。
 * </p>
 */
class GrantRowWriteBoundaryTest {

    private static final String GRANT_MAPPER_XML = "src/main/resources/mapper/grant/RoleResourcePermissionMapper.xml";
    private static final String GRANT_MAPPER_JAVA =
        "src/main/java/cn/ac/fage/accessmesh/access/grant/mapper/RoleResourcePermissionMapper.java";

    /** 允许直写授权行的类（简单名）。 */
    static final Set<String> WRITERS = Set.of(
        "PermissionGrantPlanDomainServiceImpl",
        "AutoGrantMaterializationDomainServiceImpl",
        "RoleResourcePermissionDomainServiceImpl");

    /** mapper 接口未声明、继承自 BaseMapper 的只读方法；未登记的继承调用一律按写处理（fail-closed）。 */
    static final Set<String> INHERITED_READS = Set.of();

    private static final Pattern TYPED_VARIABLE = Pattern.compile(
        "\\b(?:RoleResourcePermissionMapper|BaseMapper\\s*<\\s*RoleResourcePermission\\s*>)\\s+(\\w+)");
    private static final Pattern CHAIN_WRITE = Pattern.compile(
        "\\b(?:UpdateChain|DeleteChain)\\s*\\.\\s*of\\s*\\(\\s*RoleResourcePermission\\s*\\.\\s*class");
    private static final Pattern WRITE_SQL = Pattern.compile(
        "\\b(?:insert\\s+into|update|delete\\s+from)\\s+role_resource_permission\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
    private static final Pattern ANNOTATION_SQL = Pattern.compile("@(?:Insert|Update|Delete)\\b");

    private record Statements(Set<String> reads, Set<String> writes) {}

    @Test
    @DisplayName("授权行直写只出现在三个版本联动类内，且三类都确有写入（双向锁）")
    void grantRowWritesAreConfinedToVersionAwareWriters() throws IOException {
        Statements statements = grantMapperStatements();
        Set<String> declaredReads = statements.reads();
        Set<String> declaredWrites = statements.writes();
        List<String> violations = new ArrayList<>();
        Set<String> actualWriters = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList()) {
                String className = file.getFileName().toString().replace(".java", "");
                String source = stripComments(Files.readString(file));
                List<String> writes = writeCalls(className, source, declaredReads, declaredWrites);
                if (!writes.isEmpty()) {
                    actualWriters.add(className);
                }
                if (!WRITERS.contains(className)) {
                    violations.addAll(writes);
                }
            }
        }

        assertThat(violations)
            .as("授权行写入须经授权版本联动点（apply-grant-plan / seedGrants / recompute / 授权事实门面软删）")
            .isEmpty();
        assertThat(actualWriters)
            .as("白名单逐项有效：每个允许直写的类都必须确有授权行写入，收敛后死条目须同步移出白名单")
            .isEqualTo(WRITERS);
    }

    @Test
    @DisplayName("授权行写语句只登记在 RoleResourcePermissionMapper XML（接口注解与其他 mapper XML 不得写授权行）")
    void grantRowWriteSqlLivesOnlyInTheDedicatedMapperXml() throws IOException {
        assertThat(ANNOTATION_SQL.matcher(stripComments(Files.readString(Path.of(GRANT_MAPPER_JAVA)))).find())
            .as("接口注解 SQL 不在「XML 语句 id = 声明面」的扫描面内，写语句须写在 XML")
            .isFalse();

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "resources", "mapper"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".xml")).sorted().toList()) {
                String normalized = file.toString().replace('\\', '/');
                if (normalized.endsWith(GRANT_MAPPER_XML)) {
                    continue;
                }
                try (var input = Files.newInputStream(file)) {
                    var parser = new XPathParser(input, false, null, new XMLMapperEntityResolver());
                    for (var node : parser.evalNodes("/mapper/insert | /mapper/update | /mapper/delete")) {
                        Element element = (Element) node.getNode();
                        if (WRITE_SQL.matcher(element.getTextContent().replaceAll("\\s+", " ")).find()) {
                            offenders.add(file + "#" + element.getAttribute("id"));
                        }
                    }
                }
            }
        }

        assertThat(offenders).as("授权行写语句只能定义在 RoleResourcePermissionMapper.xml").isEmpty();
    }

    @Test
    @DisplayName("负向自证：白名单外的直写、未登记的继承调用、Chain API 与内联写 SQL 必被识别（规则有牙）")
    void scanRejectsEveryWriteShape() {
        Set<String> reads = Set.of("selectValidByRoleId");
        Set<String> writes = Set.of("softDeleteBatch");

        assertThat(writeCalls("Other", "void f(RoleResourcePermissionMapper m) { m.softDeleteBatch(ids); }", reads, writes))
            .hasSize(1);
        assertThat(writeCalls("Other", "void f(RoleResourcePermissionMapper m) { m.insert(row); }", reads, writes))
            .as("未登记的继承调用按写处理").hasSize(1);
        assertThat(writeCalls("Other", "void f(RoleResourcePermissionMapper m) { m.selectValidByRoleId(r); }", reads, writes))
            .isEmpty();
        assertThat(writeCalls("Other", "DeleteChain.of(RoleResourcePermission.class).byId(1).execute();", reads, writes))
            .hasSize(1);
        assertThat(writeCalls("Other", "jdbc.update(\"UPDATE role_resource_permission SET delete_flag = 1\")", reads, writes))
            .hasSize(1);
        // 注释里的示例调用不算写入（扫描前已剥离注释）
        assertThat(writeCalls("Other", stripComments("// RoleResourcePermissionMapper m; m.softDeleteBatch(ids)"),
            reads, writes)).isEmpty();
    }

    /** 返回代码片段内的授权行写调用（标签 = 类名#变量.方法）；是否在白名单内由调用方判定。 */
    static List<String> writeCalls(String className, String sourceWithoutComments,
                                   Set<String> declaredReads, Set<String> declaredWrites) {
        List<String> writes = new ArrayList<>();
        Set<String> variables = new TreeSet<>();
        Matcher typed = TYPED_VARIABLE.matcher(sourceWithoutComments);
        while (typed.find()) {
            variables.add(typed.group(1));
        }
        for (String variable : variables) {
            Matcher call = Pattern.compile("\\b" + Pattern.quote(variable) + "\\s*\\.\\s*(\\w+)\\s*\\(")
                .matcher(sourceWithoutComments);
            while (call.find()) {
                String method = call.group(1);
                boolean write = declaredWrites.contains(method)
                    || (!declaredReads.contains(method) && !INHERITED_READS.contains(method));
                if (write) {
                    writes.add(className + "#" + variable + "." + method);
                }
            }
        }
        if (CHAIN_WRITE.matcher(sourceWithoutComments).find()) {
            writes.add(className + "#chain-api");
        }
        Matcher literal = STRING_LITERAL.matcher(sourceWithoutComments);
        while (literal.find()) {
            if (WRITE_SQL.matcher(literal.group()).find()) {
                writes.add(className + "#inline-sql");
            }
        }
        return writes;
    }

    /** 授权行 mapper 的 XML 语句 id 按语句类型分为读/写两集（声明面，替代手工方法清单）。 */
    private static Statements grantMapperStatements() throws IOException {
        Set<String> reads = new TreeSet<>();
        Set<String> writes = new TreeSet<>();
        try (var input = Files.newInputStream(Path.of(GRANT_MAPPER_XML))) {
            var parser = new XPathParser(input, false, null, new XMLMapperEntityResolver());
            for (var node : parser.evalNodes("/mapper/select")) {
                reads.add(((Element) node.getNode()).getAttribute("id"));
            }
            for (var node : parser.evalNodes("/mapper/insert | /mapper/update | /mapper/delete")) {
                writes.add(((Element) node.getNode()).getAttribute("id"));
            }
        }
        assertThat(writes).as("声明面非空：授权行 mapper 的写语句").isNotEmpty();
        return new Statements(reads, writes);
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
    }
}
