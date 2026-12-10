/**
 * CEL 双模式编辑器模型测试（T-ACCESS-176）：初始模式、基础表单与表达式的同步规则、
 * 模式切换时的草稿去留、宿主重置。表单模型与表达式文本的互转见
 * utils/cel-basic-rules.spec.ts，这里只验证编辑器什么时候把什么文本交给宿主。
 */
import { describe, expect, it } from "vitest";
import type { BasicItem } from "@/utils/cel-basic-rules";
import { createCelEditorModel, type CelEditorModel } from "./model";

type DateRangeItem = Extract<BasicItem, { type: "DATE_RANGE" }>;
type TimeRangeItem = Extract<BasicItem, { type: "TIME_RANGE" }>;

function createHost(initial: string) {
  let current = initial;
  const emitted: string[] = [];
  const notices: string[] = [];
  const model = createCelEditorModel({
    getExpression: () => current,
    setExpression: text => {
      current = text;
      emitted.push(text);
    },
    notify: text => notices.push(text)
  });
  model.reset(initial);
  return {
    model,
    emitted,
    notices,
    current: () => current,
    /** 宿主侧把表达式换成别的值（比如换了一条记录）并通知模型 */
    replace: (text: string) => {
      current = text;
      model.reset(text);
    }
  };
}

function itemOf(model: CelEditorModel, index = 0) {
  return model.rows.value[index].data;
}

describe("createCelEditorModel（CEL 双模式编辑器）", () => {
  it("按初始表达式决定初始模式：空 → 基础模式空表单；可解析 → 基础模式并还原条件项；解析不了 → 高级模式", () => {
    const blank = createHost("");
    expect(blank.model.mode.value).toBe("basic");
    expect(blank.model.rows.value).toEqual([]);
    expect(blank.emitted).toEqual([]);

    const parsed = createHost(
      'request.dayOfWeek in [1, 2] || request.time >= "09:00" && request.time < "18:00"'
    );
    expect(parsed.model.mode.value).toBe("basic");
    expect(parsed.model.logic.value).toBe("OR");
    expect(parsed.model.rows.value.map(row => row.data)).toEqual([
      { type: "DAY_OF_WEEK", days: [1, 2] },
      { type: "TIME_RANGE", startTime: "09:00", endTime: "18:00" }
    ]);
    // 打开已有条件不改写文本：不碰表单直接保存，存的还是原文
    expect(parsed.emitted).toEqual([]);

    const advanced = createHost('subject.attrs.level == "vip"');
    expect(advanced.model.mode.value).toBe("advanced");
    expect(advanced.emitted).toEqual([]);
  });

  it("基础模式：条件项全部填完才更新表达式；有未填完条件项时保留原表达式并标 basicIncomplete，删空时给出空串", () => {
    const host = createHost("");
    host.model.addRow();
    // 新增空行：不发出无意义空覆写，通过 basicIncomplete 拦截提交
    expect(host.emitted).toEqual([]);
    expect(host.model.basicIncomplete.value).toBe(true);

    (itemOf(host.model) as DateRangeItem).startDate = "2026-01-01";
    host.model.syncFromBasic();
    expect(host.current()).toBe("");
    expect(host.model.basicPreview.value).toBe("");
    expect(host.model.basicIncomplete.value).toBe(true);

    (itemOf(host.model) as DateRangeItem).endDate = "2026-12-31";
    host.model.syncFromBasic();
    const expected =
      'request.date >= "2026-01-01" && request.date <= "2026-12-31"';
    expect(host.current()).toBe(expected);
    expect(host.model.basicComplete.value).toBe(true);
    expect(host.model.basicIncomplete.value).toBe(false);

    // 已有一条完整条件项，再加一条没填完的：不覆写宿主已有表达式，basicIncomplete=true 由宿主拦截提交
    host.model.addRow();
    expect(host.current()).toBe(expected);
    expect(host.model.basicComplete.value).toBe(false);
    expect(host.model.basicIncomplete.value).toBe(true);
    // 预览仍只输出完整条件项
    expect(host.model.basicPreview.value).toBe(expected);

    host.model.removeRow(1);
    expect(host.current()).toBe(expected);
    expect(host.model.basicIncomplete.value).toBe(false);

    host.model.removeRow(0);
    expect(host.current()).toBe("");
    expect(host.model.basicIncomplete.value).toBe(false);
  });

  it("切到高级模式保留当前表达式；文本没变时切回基础模式，未填完的草稿原样恢复（含已有完整项加未填完项）", () => {
    const host = createHost("");
    host.model.addRow();
    (itemOf(host.model) as DateRangeItem).startDate = "2026-01-01";
    host.model.syncFromBasic();

    host.model.requestMode("advanced");
    expect(host.model.mode.value).toBe("advanced");
    expect(host.model.basicIncomplete.value).toBe(false);
    expect(host.current()).toBe("");
    expect(host.emitted).toEqual([]);

    host.model.requestMode("basic");
    expect(host.model.mode.value).toBe("basic");
    expect(host.model.basicIncomplete.value).toBe(true);
    expect(itemOf(host.model)).toMatchObject({
      type: "DATE_RANGE",
      startDate: "2026-01-01",
      endDate: ""
    });

    // 已有完整项再添未填完项：切到高级模式仍可见已有表达式，未改文本切回基础模式不丢未填完项
    const existing =
      'request.date >= "2026-01-01" && request.date <= "2026-12-31"';
    const withExisting = createHost(existing);
    withExisting.model.addRow();
    expect(withExisting.current()).toBe(existing);
    withExisting.model.requestMode("advanced");
    expect(withExisting.current()).toBe(existing);
    withExisting.model.requestMode("basic");
    expect(withExisting.model.rows.value).toHaveLength(2);
    expect(withExisting.model.basicIncomplete.value).toBe(true);
  });

  it("高级模式输入透传给宿主；之后切回基础模式以当前文本为准重建表单", () => {
    const host = createHost("");
    host.model.requestMode("advanced");
    host.model.editExpression("request.hour >= 9 && request.hour < 18");
    expect(host.current()).toBe("request.hour >= 9 && request.hour < 18");

    host.model.requestMode("basic");
    expect(host.model.mode.value).toBe("basic");
    expect(host.model.rows.value.map(row => row.data)).toEqual([
      { type: "TIME_RANGE", startTime: "09:00", endTime: "18:00" }
    ]);
  });

  it("当前文本解析不了时拒绝切回基础模式：提示并留在高级模式", () => {
    const host = createHost('subject.attrs.level == "vip"');
    host.model.requestMode("basic");
    expect(host.model.mode.value).toBe("advanced");
    expect(host.notices).toEqual([
      "当前表达式无法用基础表单表示，请在高级模式编辑"
    ]);
    expect(host.emitted).toEqual([]);
  });

  it("模式切换只认两个取值；切到当前模式不做任何事", () => {
    const host = createHost("");
    host.model.requestMode("advanced");
    host.model.requestMode("advanced");
    expect(host.emitted).toEqual([]);
    host.model.requestMode("basic");
    expect(host.model.mode.value).toBe("basic");
    host.model.requestMode("whatever");
    expect(host.model.mode.value).toBe("advanced");
  });

  it("宿主把表达式换成别的值时按新文本重新初始化；宿主回写模型刚给出的值不算重置", () => {
    const host = createHost("");
    host.model.addRow();
    (itemOf(host.model) as TimeRangeItem).startTime = "09:00";
    host.model.syncFromBasic();
    // v-model 回流：宿主把模型刚给出的空串再传回来，草稿不能被清掉
    host.model.reset("");
    expect(itemOf(host.model)).toMatchObject({ startTime: "09:00" });

    host.replace("request.dayOfWeek in [3]");
    expect(host.model.rows.value.map(row => row.data)).toEqual([
      { type: "DAY_OF_WEEK", days: [3] }
    ]);
    expect(host.model.logic.value).toBe("AND");
    expect(host.model.mode.value).toBe("basic");

    host.replace("has(resource.attrs.department)");
    expect(host.model.mode.value).toBe("advanced");
    expect(host.model.rows.value).toEqual([]);
  });

  it("网段录入：合法片段进入列表并生成表达式，非法片段被忽略并提示，重复片段不重复录入", () => {
    const host = createHost("");
    host.model.addRow();
    const row = host.model.rows.value[0];
    host.model.changeType(row, "IP_BLACKLIST");
    expect(itemOf(host.model)).toEqual({ type: "IP_BLACKLIST", cidrs: [] });

    host.model.cidrInputs[row.key] =
      "10.0.0.0/8, 192.168.1.0/24\n10.0.0.0/8 not-an-ip";
    host.model.addCidr(row);
    expect(host.notices).toEqual(["已忽略非法 IP 或网段：not-an-ip"]);
    expect(itemOf(host.model)).toEqual({
      type: "IP_BLACKLIST",
      cidrs: ["10.0.0.0/8", "192.168.1.0/24"]
    });
    expect(host.model.cidrInputs[row.key]).toBe("");
    expect(host.current()).toBe(
      '!(cidrMatch(request.ip, ["10.0.0.0/8", "192.168.1.0/24"]))'
    );

    host.model.removeCidr(row, "10.0.0.0/8");
    expect(host.current()).toBe('!(cidrMatch(request.ip, ["192.168.1.0/24"]))');
    host.model.removeCidr(row, "192.168.1.0/24");
    // 删空该行网段后该行未填完：保留上次有效表达式并标 basicIncomplete 拦截提交
    expect(host.model.basicIncomplete.value).toBe(true);
    expect(host.current()).toBe('!(cidrMatch(request.ip, ["192.168.1.0/24"]))');

    // 空输入回车不产生任何提示与改动
    host.model.addCidr(row);
    expect(host.notices).toHaveLength(1);
  });

  it("切换条件类型清空旧参数与网段输入草稿；删除行一并清理其网段输入", () => {
    const host = createHost('cidrMatch(request.ip, ["10.0.0.0/8"])');
    const row = host.model.rows.value[0];
    expect(itemOf(host.model)).toEqual({
      type: "IP_WHITELIST",
      cidrs: ["10.0.0.0/8"]
    });
    host.model.cidrInputs[row.key] = "draft";

    host.model.changeType(row, "TIME_RANGE");
    expect(itemOf(host.model)).toEqual({
      type: "TIME_RANGE",
      startTime: "",
      endTime: ""
    });
    expect(host.model.cidrInputs[row.key]).toBeUndefined();
    expect(host.model.basicIncomplete.value).toBe(true);
    expect(host.current()).toBe('cidrMatch(request.ip, ["10.0.0.0/8"])');

    host.model.cidrInputs[row.key] = "draft";
    host.model.removeRow(0);
    expect(host.model.rows.value).toEqual([]);
    expect(host.model.cidrInputs[row.key]).toBeUndefined();
    expect(host.current()).toBe("");
  });

  it("切换条件项之间的连接逻辑后重新生成表达式", () => {
    const host = createHost(
      'request.dayOfWeek in [1, 2] && cidrMatch(request.ip, ["10.0.0.0/8"])'
    );
    host.model.logic.value = "OR";
    host.model.syncFromBasic();
    expect(host.current()).toBe(
      'request.dayOfWeek in [1, 2] || cidrMatch(request.ip, ["10.0.0.0/8"])'
    );
  });
});
