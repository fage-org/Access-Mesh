/**
 * 扩展属性里系统设置的分离、合并与拦截项识别（T-FE-087）。
 *
 * 表单把 extra 拆成两处保存：值合法的系统设置交给明确字段，其余键与值不合法的
 * 系统设置留在「扩展属性」文本框，提交时合并回一个字符串。本组用例锁三件事：
 * 分离只带走值合法的系统设置；合并后其余键的文本与打开表单时逐字相同（大整数、
 * 数字格式、键顺序不经过程序重新序列化）；文本框里出现的值合法系统设置能被识别。
 */
import { describe, expect, it } from "vitest";
import {
  createSystemSettingSplitter,
  type SystemSettingRule
} from "./extra-system-settings";

const isNonBlankString = (value: unknown) =>
  typeof value === "string" && value.trim() !== "";

const RULES: SystemSettingRule[] = [
  { key: "mode", label: "模式", isValid: v => v === "A" || v === "B" },
  { key: "owner", label: "所有者", isValid: isNonBlankString }
];

const splitter = createSystemSettingSplitter(RULES);

describe("系统设置的分离", () => {
  it.each([null, undefined, "", "   "])("没有内容时两段都为空：%s", extra => {
    expect(splitter.split(extra)).toEqual({ settings: "", rest: "" });
  });

  it.each(["bad json", "[1,2]", '"text"', '{"a":', "123"])(
    "不是 JSON 对象时不分离，原文留给服务端拒绝：%s",
    extra => {
      expect(splitter.split(extra)).toEqual({ settings: "", rest: extra });
    }
  );

  it("空对象原样保留在文本框，不被改写成空串", () => {
    expect(splitter.split("{}")).toEqual({ settings: "", rest: "{}" });
  });

  it("值合法的系统设置交给明确字段，其余键留在文本框", () => {
    expect(
      splitter.split('{"maxDepth":3,"mode":"A","owner":"example-service"}')
    ).toEqual({
      settings: '{"mode":"A","owner":"example-service"}',
      rest: '{"maxDepth":3}'
    });
  });

  it("值不合法的系统设置留在文本框", () => {
    expect(
      splitter.split('{"maxDepth":3,"mode":"FUTURE","owner":"","note":"x"}')
    ).toEqual({
      settings: "",
      rest: '{"maxDepth":3,"mode":"FUTURE","owner":"","note":"x"}'
    });
  });

  it("全部键都是值合法的系统设置时文本框为空", () => {
    expect(splitter.split('{"mode":"A","owner":"svc"}')).toEqual({
      settings: '{"mode":"A","owner":"svc"}',
      rest: ""
    });
  });

  it("其余键的文本逐字保留：大整数、数字格式与键顺序不重新序列化", () => {
    const rest = '{"big":9007199254740993,"prec":1.230,"2":"b","1":"a"}';
    expect(splitter.split(`{"mode":"A",${rest.slice(1)}`)).toEqual({
      settings: '{"mode":"A"}',
      rest
    });
  });

  it("嵌套对象里的同名键不是系统设置，不受影响", () => {
    const extra = '{"mode":"A","a":{"mode":"FUTURE","owner":null}}';
    expect(splitter.split(extra)).toEqual({
      settings: '{"mode":"A"}',
      rest: '{"a":{"mode":"FUTURE","owner":null}}'
    });
  });

  it("键名只是包含系统设置键的名字时不匹配", () => {
    const extra = '{"modeX":"A","xmode":"B","owner2":"svc","modes":"A"}';
    expect(splitter.split(extra)).toEqual({ settings: "", rest: extra });
  });

  it("值文本里出现花括号、逗号、冒号与转义引号时切分位置仍然正确", () => {
    const extra =
      '{"mode":"A","note":"a } , \\" : { b","owner":"svc","list":[{",":"}"},"x"],"x":1}';
    expect(splitter.split(extra)).toEqual({
      settings: '{"mode":"A","owner":"svc"}',
      rest: '{"note":"a } , \\" : { b","list":[{",":"}"},"x"],"x":1}'
    });
  });

  it("重复键按后者取值：前一个不合法、后一个合法时整体交给明确字段", () => {
    expect(splitter.split('{"mode":"FUTURE","mode":"A","k":1}')).toEqual({
      settings: '{"mode":"A"}',
      rest: '{"k":1}'
    });
  });

  it("键名里的转义序列按解码后的名字匹配", () => {
    expect(splitter.split('{"m\\u006fde":"A","k":1}')).toEqual({
      settings: '{"mode":"A"}',
      rest: '{"k":1}'
    });
  });

  it("系统设置按规则声明顺序输出，与原串里的顺序无关", () => {
    expect(splitter.split('{"owner":"svc","mode":"B"}')).toEqual({
      settings: '{"mode":"B","owner":"svc"}',
      rest: ""
    });
  });
});

describe("系统设置的合并", () => {
  it("文本框为空时结果就是系统设置", () => {
    expect(splitter.merge('{"mode":"A"}', "")).toBe('{"mode":"A"}');
    expect(splitter.merge('{"mode":"A"}', "   ")).toBe('{"mode":"A"}');
  });

  it("两段都为空时结果为空，不序列化为空对象", () => {
    expect(splitter.merge("", "")).toBe("");
  });

  it("没有系统设置时文本框内容原样提交，显式空对象与空白都保留", () => {
    expect(splitter.merge("", "{}")).toBe("{}");
    expect(splitter.merge("", '  {"k":1}  ')).toBe('  {"k":1}  ');
  });

  it.each(["bad json", "[1,2]", "{} {}", "null"])(
    "文本框不是 JSON 对象时无法并入系统设置，原文留给服务端拒绝：%s",
    rest => {
      expect(splitter.merge('{"mode":"A"}', rest)).toBe(rest);
    }
  );

  it("其余键在前、系统设置在后，其余键文本逐字保留", () => {
    expect(
      splitter.merge('{"mode":"A"}', '{"big":9007199254740993,"prec":1.230}')
    ).toBe('{"big":9007199254740993,"prec":1.230,"mode":"A"}');
  });

  it("文本框只剩空对象时结果就是系统设置", () => {
    expect(splitter.merge('{"mode":"A"}', "{ }")).toBe('{"mode":"A"}');
  });

  it("文本框里残留的系统设置被明确字段的同名值覆盖", () => {
    expect(
      splitter.merge('{"mode":"A"}', '{"mode":"FUTURE","owner":"","k":1}')
    ).toBe('{"owner":"","k":1,"mode":"A"}');
  });

  it("明确字段没有设置的系统设置键留在文本框，原样提交", () => {
    expect(splitter.merge('{"mode":"A"}', '{"owner":"","k":1}')).toBe(
      '{"owner":"","k":1,"mode":"A"}'
    );
  });
});

describe("文本框里的系统设置识别", () => {
  it("返回文本里值合法的系统设置键，按规则声明顺序", () => {
    expect(
      splitter.findInText('{"k":1,"owner":"svc","mode":"A","other":"x"}')
    ).toEqual(["mode", "owner"]);
  });

  it("值不合法或没有出现的键不算", () => {
    expect(splitter.findInText('{"mode":"FUTURE","k":1}')).toEqual([]);
  });

  it("嵌套对象里的同名键不算", () => {
    expect(splitter.findInText('{"a":{"mode":"A"}}')).toEqual([]);
  });

  it.each(["bad json", "[1,2]", ""])(
    "不是 JSON 对象时没有可识别的键：%s",
    text => {
      expect(splitter.findInText(text)).toEqual([]);
    }
  );

  it("残留项：值不合法、且明确字段没有同名值的系统设置键", () => {
    expect(
      splitter.findInvalidInText(
        '{"mode":"FUTURE","owner":"","k":1}',
        '{"owner":"svc"}'
      )
    ).toEqual(["mode"]);
    expect(splitter.findInvalidInText('{"mode":"A","k":1}', "")).toEqual([]);
    expect(splitter.findInvalidInText("bad json", "")).toEqual([]);
  });
});
