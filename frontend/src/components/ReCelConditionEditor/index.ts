import reCelConditionEditor from "./src/index.vue";
import { withInstall } from "@pureadmin/utils";

/** CEL 条件双模式编辑器：基础模式（表单生成表达式）/ 高级模式（表达式输入 + 变量说明） */
export const ReCelConditionEditor = withInstall(reCelConditionEditor);

export default ReCelConditionEditor;
