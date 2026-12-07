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
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 行锁查询的加锁顺序约束（T-ACCESS-170，重构方案 §4.3）：同表批量 {@code FOR UPDATE} 必须按
 * {@code ORDER BY id} 加锁，否则两个事务以不同顺序锁同一批行会形成行锁死锁。
 * <p>
 * 断言面 = access-service 全部 mapper XML 语句。注解 SQL 不在 XML 扫描面内，故同时断言
 * mapper 接口源码不出现行锁子句——新增行锁查询须写在 XML，才能被本断言覆盖。
 * </p>
 */
class RowLockQueryOrderTest {

    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");
    private static final Pattern ROW_LOCK = Pattern.compile("\\bfor\\s+(no\\s+key\\s+update|update|share|key\\s+share)\\b");
    private static final Pattern ORDERED_ROW_LOCK = Pattern.compile(
        "\\border\\s+by\\s+id(\\s+asc)?\\s+for\\s+(no\\s+key\\s+update|update|share|key\\s+share)\\b");

    private record Statement(String label, String sql, boolean batch) {}

    @Test
    @DisplayName("批量行锁查询按 id 排序加锁")
    void batchRowLockQueriesLockInIdOrder() throws IOException {
        List<Statement> rowLocks = xmlStatements().filter(s -> ROW_LOCK.matcher(s.sql()).find()).toList();
        List<Statement> batch = rowLocks.stream().filter(Statement::batch).toList();

        assertThat(batch).as("扫描面非空：仓库现有批量行锁查询").isNotEmpty();
        for (Statement statement : batch) {
            assertThat(ORDERED_ROW_LOCK.matcher(statement.sql()).find())
                .as("%s 批量行锁须 ORDER BY id", statement.label())
                .isTrue();
        }
    }

    @Test
    @DisplayName("mapper 接口注解 SQL 不含行锁子句")
    void mapperInterfacesDeclareNoRowLockInAnnotations() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith("Mapper.java")).sorted().toList()) {
                // 只看注解字符串字面量：注释里的「SELECT FOR UPDATE」说明文字不算行锁查询
                String withoutComments = Files.readString(file)
                    .replaceAll("(?s)/\\*.*?\\*/", " ")
                    .replaceAll("(?m)//.*$", " ");
                Matcher literal = STRING_LITERAL.matcher(withoutComments);
                boolean declared = false;
                while (!declared && literal.find()) {
                    declared = ROW_LOCK.matcher(literal.group().toLowerCase(Locale.ROOT)).find();
                }
                if (declared) {
                    offenders.add(file.toString());
                }
            }
        }

        assertThat(offenders).as("行锁查询须写在 mapper XML 以被排序断言覆盖").isEmpty();
    }

    private Stream<Statement> xmlStatements() throws IOException {
        List<Statement> statements = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "resources", "mapper"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".xml")).sorted().toList()) {
                try (var input = Files.newInputStream(file)) {
                    var parser = new XPathParser(input, false, null, new XMLMapperEntityResolver());
                    for (var node : parser.evalNodes("/mapper/select | /mapper/insert | /mapper/update | /mapper/delete")) {
                        Element element = (Element) node.getNode();
                        String sql = element.getTextContent().replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
                        boolean batch = element.getElementsByTagName("foreach").getLength() > 0;
                        statements.add(new Statement(file + "#" + element.getAttribute("id"), sql, batch));
                    }
                }
            }
        }
        return statements.stream();
    }
}
