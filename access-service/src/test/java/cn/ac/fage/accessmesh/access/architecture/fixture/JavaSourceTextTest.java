package cn.ac.fage.accessmesh.access.architecture.fixture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 架构扫描词法助手的负向自证：字面量里的注释起始符不当注释、注释里的代码不当源码、长字面量不撑爆线程栈。
 */
class JavaSourceTextTest {

    @Test
    @DisplayName("字面量里的 /* 与 // 不是注释：保留字面量，不吞掉后面的代码")
    void literalsSurviveCommentStripping() {
        String source = "String pattern = \"/oauth2/**\"; // securityMatcher(...)\n"
                + "String url = \"https://example.com/a\"; /* 块注释 softDeleteBatch(ids) */ int after = 1;\n"
                + "// RoleResourcePermissionMapper m; m.softDeleteBatch(ids)\n"
                + "int last = 2;";

        String stripped = JavaSourceText.withoutComments(source);

        assertThat(stripped).contains("\"/oauth2/**\"").contains("\"https://example.com/a\"")
                .contains("int after = 1;").contains("int last = 2;")
                .doesNotContain("securityMatcher").doesNotContain("softDeleteBatch");
        assertThat(JavaSourceText.stringLiterals(stripped))
                .containsExactly("\"/oauth2/**\"", "\"https://example.com/a\"");
    }

    @Test
    @DisplayName("字符字面量里的引号不打开字符串：之后的字面量照常识别")
    void quoteInsideCharLiteralIsNotAStringStart() {
        assertThat(JavaSourceText.stringLiterals("char quote = '\"'; String path = \"/* not a comment\";"))
                .containsExactly("\"/* not a comment\"");
    }

    @Test
    @DisplayName("长字面量不逐字符递归：十万字符的字面量照常剥离注释并取到")
    void longLiteralDoesNotOverflowTheStack() {
        String literal = "\"" + "a".repeat(100_000) + "\"";

        String stripped = JavaSourceText.withoutComments(literal + " // 尾注释");

        assertThat(stripped).isEqualTo(literal + "  ");
        assertThat(JavaSourceText.STRING_LITERAL.matcher(stripped).results().count()).isEqualTo(1);
    }
}
