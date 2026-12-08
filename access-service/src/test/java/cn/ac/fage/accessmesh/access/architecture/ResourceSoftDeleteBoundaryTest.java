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
 * 资源行软删入口边界（T-ACCESS-171，重构方案 §5.1）：{@code resource_entity} 行的软删只允许出现在
 * 统一资源删除入口与主体/类型投影清理两类位置。
 * <p>
 * 管理面删除、外部同步单条 DELETE、全量同步漂移删除、接口同步 FULL 孤儿清理与删除 ServiceConfig
 * 此前各自软删资源行，清理动作互不一致（同步删除与服务删除留下指向已删资源的授权行，管理面删除
 * 不收缩依赖图）。新增一条绕过 {@code ResourceDeletionDomainService} 的软删路径会让「任一通道删除
 * 同一资源产生同一业务结果」再次破裂；本断言在评审前拦住这类回流。
 * </p>
 * <p>
 * 扫描面（源码文本，注释已剥离）：以 {@code ResourceEntityMapper}、
 * {@code BaseMapper<ResourceEntity>} 或 {@code ResourceEntityDomainService} 声明的变量上的
 * {@code softDeleteBatch} 调用、Chain API 删除、Java 字符串字面量内的写 SQL，以及
 * {@code ResourceEntityMapper.xml} 之外全部 mapper XML 中改 {@code resource_entity} 行的语句。
 * </p>
 */
class ResourceSoftDeleteBoundaryTest {

    private static final String RESOURCE_MAPPER_XML = "src/main/resources/mapper/resource/ResourceEntityMapper.xml";

    /** 允许软删资源行的类（简单名）。 */
    static final Set<String> SOFT_DELETERS = Set.of(
        "ResourceDeletionDomainServiceImpl",
        "ResourceEntityDomainServiceImpl",
        "LocalProjectionDomainServiceImpl",
        "BatchAdminUserProjectionWriter",
        "TypeDefinitionAppServiceImpl");

    private static final Pattern TYPED_VARIABLE = Pattern.compile(
        "\\b(?:ResourceEntityMapper|BaseMapper\\s*<\\s*ResourceEntity\\s*>|ResourceEntityDomainService)\\s+(\\w+)");
    private static final Pattern CHAIN_DELETE = Pattern.compile(
        "\\bDeleteChain\\s*\\.\\s*of\\s*\\(\\s*ResourceEntity\\s*\\.\\s*class");
    private static final Pattern WRITE_SQL = Pattern.compile(
        "\\bupdate\\s+resource_entity\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"");

    @Test
    @DisplayName("资源行软删只出现在统一删除入口与投影清理类内，且白名单逐项有效（双向锁）")
    void resourceSoftDeletesAreConfinedToTheUnifiedEntryAndProjectionCleanup() throws IOException {
        List<String> violations = new ArrayList<>();
        Set<String> actualSoftDeleters = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".java")).sorted().toList()) {
                String className = file.getFileName().toString().replace(".java", "");
                List<String> writes = softDeleteCalls(className, Files.readString(file));
                if (!writes.isEmpty()) {
                    actualSoftDeleters.add(className);
                }
                if (!SOFT_DELETERS.contains(className)) {
                    violations.addAll(writes);
                }
            }
        }

        assertThat(violations)
            .as("资源行软删须经 ResourceDeletionDomainService（主体/类型投影清理除外）")
            .isEmpty();
        assertThat(actualSoftDeleters)
            .as("白名单逐项有效：每个允许软删资源行的类都必须确有软删调用，收敛后死条目须同步移出白名单")
            .isEqualTo(SOFT_DELETERS);
    }

    @Test
    @DisplayName("改资源行的写语句只登记在 ResourceEntityMapper XML（其他 mapper XML 不得写资源行）")
    void resourceRowWriteSqlLivesOnlyInTheDedicatedMapperXml() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "resources", "mapper"))) {
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".xml")).sorted().toList()) {
                if (file.toString().replace('\\', '/').endsWith(RESOURCE_MAPPER_XML)) {
                    continue;
                }
                try (var input = Files.newInputStream(file)) {
                    var parser = new XPathParser(input, false, null, new XMLMapperEntityResolver());
                    for (var node : parser.evalNodes("/mapper/insert | /mapper/update | /mapper/delete")) {
                        if (WRITE_SQL.matcher(((Element) node.getNode()).getTextContent().replaceAll("\\s+", " ")).find()) {
                            offenders.add(file + "#" + ((Element) node.getNode()).getAttribute("id"));
                        }
                    }
                }
            }
        }

        assertThat(offenders).as("资源行写语句只能定义在 ResourceEntityMapper.xml").isEmpty();
    }

    @Test
    @DisplayName("负向自证：白名单外的软删调用、Chain API 与内联写 SQL 必被识别（规则有牙）")
    void scanRejectsEverySoftDeleteShape() {
        assertThat(softDeleteCalls("Other", "void f(ResourceEntityMapper m) { m.softDeleteBatch(tenantId, ids, now); }"))
            .hasSize(1);
        assertThat(softDeleteCalls("Other",
            "void f(cn.ac.fage.accessmesh.access.resource.service.domain.ResourceEntityDomainService service) { service.softDeleteBatch(1L, ids, now); }"))
            .as("全限定名声明的变量同样纳入扫描").hasSize(1);
        assertThat(softDeleteCalls("Other", "void f(ResourceEntityMapper m) { m.insert(row); m.selectValidById(1L); }"))
            .as("资源行的其他读写不在本边界内（只锁软删）").isEmpty();
        assertThat(softDeleteCalls("Other", "DeleteChain.of(ResourceEntity.class).byId(1).execute();")).hasSize(1);
        assertThat(softDeleteCalls("Other", "jdbc.update(\"UPDATE resource_entity SET delete_flag = id\")")).hasSize(1);
        // 注释里的示例调用不算写入（扫描前已剥离注释）
        assertThat(softDeleteCalls("Other", stripComments("// ResourceEntityMapper m; m.softDeleteBatch(ids)"))).isEmpty();
    }

    /** 返回代码片段内的资源行软删调用（标签 = 类名#变量.方法）；是否在白名单内由调用方判定。 */
    static List<String> softDeleteCalls(String className, String rawSource) {
        String source = stripComments(rawSource);
        List<String> writes = new ArrayList<>();
        Set<String> variables = new TreeSet<>();
        Matcher typed = TYPED_VARIABLE.matcher(source);
        while (typed.find()) {
            variables.add(typed.group(1));
        }
        for (String variable : variables) {
            Matcher call = Pattern.compile("\\b" + Pattern.quote(variable) + "\\s*\\.\\s*softDeleteBatch\\s*\\(")
                .matcher(source);
            while (call.find()) {
                writes.add(className + "#" + variable + ".softDeleteBatch");
            }
        }
        if (CHAIN_DELETE.matcher(source).find()) {
            writes.add(className + "#chain-api");
        }
        Matcher literal = STRING_LITERAL.matcher(source);
        while (literal.find()) {
            if (WRITE_SQL.matcher(literal.group()).find()) {
                writes.add(className + "#inline-sql");
            }
        }
        return writes;
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("(?m)//.*$", " ");
    }
}
