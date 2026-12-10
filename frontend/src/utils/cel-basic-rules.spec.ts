/**
 * CEL 基础模式（表单 ↔ 表达式）纯函数测试（T-ACCESS-176）。
 *
 * 生成文本与服务端规范化同形这件事由两侧共同锁定：本文件锁定前端生成与解析互逆，
 * perm-common `CelConditionRuntimeCompileTest`（前端基础模式生成形态）用同一批文本锁定
 * 服务端可编译且规范化幂等——任何一侧改了文本形态，另一侧的用例会失败。
 */
import { describe, expect, it } from "vitest";
import {
  buildBasicCel,
  createEmptyBasicItem,
  createEmptyBasicRules,
  findBasicItemProblem,
  isBasicRulesComplete,
  isValidCidrInput,
  parseBasicCel,
  type BasicItem,
  type BasicLogic
} from "./cel-basic-rules";

const DATE_RANGE: BasicItem = {
  type: "DATE_RANGE",
  startDate: "2026-01-01",
  endDate: "2026-12-31"
};
const WORK_HOURS: BasicItem = {
  type: "TIME_RANGE",
  startTime: "09:00",
  endTime: "18:00"
};
const NIGHT: BasicItem = {
  type: "TIME_RANGE",
  startTime: "22:00",
  endTime: "06:00"
};
const WEEKDAYS: BasicItem = { type: "DAY_OF_WEEK", days: [1, 2] };
const WHITELIST: BasicItem = {
  type: "IP_WHITELIST",
  cidrs: ["10.0.0.0/8"]
};
const BLACKLIST: BasicItem = {
  type: "IP_BLACKLIST",
  cidrs: ["10.9.0.0/16"]
};

describe("buildBasicCel（表单 → 规范 CEL）", () => {
  it("单个条件项的服务端规范形态", () => {
    expect(buildBasicCel("AND", [DATE_RANGE])).toBe(
      'request.date >= "2026-01-01" && request.date <= "2026-12-31"'
    );
    // 时间范围含开始、不含结束
    expect(buildBasicCel("AND", [WORK_HOURS])).toBe(
      'request.time >= "09:00" && request.time < "18:00"'
    );
    // 开始晚于结束 = 跨午夜，两段区间取「或」
    expect(buildBasicCel("AND", [NIGHT])).toBe(
      'request.time >= "22:00" || request.time < "06:00"'
    );
    expect(buildBasicCel("AND", [WEEKDAYS])).toBe(
      "request.dayOfWeek in [1, 2]"
    );
    expect(
      buildBasicCel("AND", [
        {
          type: "IP_WHITELIST",
          cidrs: ["10.0.0.0/8", "192.168.0.0/16"]
        }
      ])
    ).toBe('cidrMatch(request.ip, ["10.0.0.0/8", "192.168.0.0/16"])');
    expect(buildBasicCel("AND", [BLACKLIST])).toBe(
      '!(cidrMatch(request.ip, ["10.9.0.0/16"]))'
    );
  });

  it("「且」逻辑：条件项用 && 连接，跨午夜时段加括号", () => {
    expect(buildBasicCel("AND", [WEEKDAYS, NIGHT])).toBe(
      'request.dayOfWeek in [1, 2] && (request.time >= "22:00" || request.time < "06:00")'
    );
    expect(buildBasicCel("AND", [WEEKDAYS, WORK_HOURS, WHITELIST])).toBe(
      'request.dayOfWeek in [1, 2] && request.time >= "09:00" && request.time < "18:00" && cidrMatch(request.ip, ["10.0.0.0/8"])'
    );
  });

  it("「或」逻辑：条件项用 || 连接，时段内部的 && 不加括号", () => {
    expect(buildBasicCel("OR", [WEEKDAYS, WORK_HOURS, BLACKLIST])).toBe(
      'request.dayOfWeek in [1, 2] || request.time >= "09:00" && request.time < "18:00" || !(cidrMatch(request.ip, ["10.9.0.0/16"]))'
    );
    expect(buildBasicCel("OR", [NIGHT, WEEKDAYS])).toBe(
      'request.time >= "22:00" || request.time < "06:00" || request.dayOfWeek in [1, 2]'
    );
  });

  it("未填完的条件项不输出；没有完整条件项时为空串", () => {
    expect(
      buildBasicCel("AND", [DATE_RANGE, createEmptyBasicItem("TIME_RANGE")])
    ).toBe(buildBasicCel("AND", [DATE_RANGE]));
    expect(buildBasicCel("OR", [createEmptyBasicItem("DAY_OF_WEEK")])).toBe("");
    expect(buildBasicCel("AND", [])).toBe("");
  });
});

describe("parseBasicCel（CEL → 表单）", () => {
  it("空表达式得到空表单", () => {
    expect(parseBasicCel("")).toEqual(createEmptyBasicRules());
    expect(parseBasicCel("  \n ")).toEqual(createEmptyBasicRules());
    expect(parseBasicCel(null)).toEqual(createEmptyBasicRules());
    expect(parseBasicCel(undefined)).toEqual(createEmptyBasicRules());
  });

  it("基础模式生成的文本逐字解析回同一份表单（条件项组合 × 两种逻辑 × 次序）", () => {
    const pool = [
      DATE_RANGE,
      WORK_HOURS,
      NIGHT,
      { type: "TIME_RANGE", startTime: "20:00", endTime: "04:00" },
      { type: "TIME_RANGE", startTime: "11:00", endTime: "12:00" },
      {
        type: "DATE_RANGE",
        startDate: "2026-02-01",
        endDate: "2026-02-28"
      },
      WEEKDAYS,
      WHITELIST,
      BLACKLIST
    ];
    const logics: BasicLogic[] = ["AND", "OR"];
    let checked = 0;
    for (const logic of logics) {
      for (const first of pool) {
        for (const second of [...pool, null]) {
          for (const third of [...pool, null]) {
            const items = [first, second, third].filter(
              (item): item is BasicItem => item !== null
            );
            const text = buildBasicCel(logic, items);
            const parsed = parseBasicCel(text);
            // 只有一个条件项时连接逻辑从文本上看不出来，解析结果按「全部满足」返回
            const expectedLogic = items.length > 1 ? logic : "AND";
            expect(parsed, text).toEqual({ logic: expectedLogic, items });
            expect(buildBasicCel(parsed!.logic, parsed!.items), text).toBe(
              text
            );
            checked++;
          }
        }
      }
    }
    expect(checked).toBe(logics.length * pool.length * (pool.length + 1) ** 2);
  });

  it("容忍空白、单引号与冗余括号", () => {
    expect(
      parseBasicCel(
        "  request.time >= '09:00'\n            && request.time < '18:00' "
      )
    ).toEqual({ logic: "AND", items: [WORK_HOURS] });
    expect(
      parseBasicCel('(request.time >= "09:00" && request.time < "18:00")')
    ).toEqual({ logic: "AND", items: [WORK_HOURS] });
    expect(parseBasicCel("request.dayOfWeek in [1,2,3]")).toEqual({
      logic: "AND",
      items: [{ type: "DAY_OF_WEEK", days: [1, 2, 3] }]
    });
  });

  it("两个边界的次序与间隔不限：同一变量上的边界配成一个范围", () => {
    expect(
      parseBasicCel('request.time < "18:00" && request.time >= "09:00"')
    ).toEqual({ logic: "AND", items: [WORK_HOURS] });
    expect(
      parseBasicCel(
        'request.time >= "09:00" && request.dayOfWeek in [1] && request.time < "18:00"'
      )
    ).toEqual({
      logic: "AND",
      items: [WORK_HOURS, { type: "DAY_OF_WEEK", days: [1] }]
    });
    expect(
      parseBasicCel(
        'request.date >= "2026-01-01" && request.date <= "2026-01-31" || request.date >= "2026-02-01" && request.date <= "2026-02-28"'
      )
    ).toEqual({
      logic: "OR",
      items: [
        { type: "DATE_RANGE", startDate: "2026-01-01", endDate: "2026-01-31" },
        { type: "DATE_RANGE", startDate: "2026-02-01", endDate: "2026-02-28" }
      ]
    });
  });

  it("整点写法 request.hour 等价折算成时间范围", () => {
    expect(parseBasicCel("request.hour >= 9 && request.hour < 18")).toEqual({
      logic: "AND",
      items: [WORK_HOURS]
    });
    expect(parseBasicCel("request.hour >= 22 || request.hour < 6")).toEqual({
      logic: "AND",
      items: [NIGHT]
    });
    // 上界「小于 24」恒真，不构成范围的另一半
    expect(parseBasicCel("request.hour >= 9 && request.hour < 24")).toBeNull();
  });

  it("落不进基础模型的表达式返回 null（留在高级模式）", () => {
    const unsupported = [
      'subject.attrs.level == "vip"',
      "has(subject.attrs.level)",
      "request.dayOfWeek <= 5",
      "request.hour >= 9",
      'request.date > "2026-01-01"',
      'request.time >= "9:00" && request.time < "18:00"',
      'request.time >= "09:00" && request.time <= "18:00"',
      // 且与或混用：条件项之间只能用同一个逻辑连接
      'request.dayOfWeek in [1] && request.time >= "09:00" || request.ip == "1.2.3.4"',
      "!(request.dayOfWeek in [1])",
      "request.dayOfWeek in []",
      "request.dayOfWeek in [0]",
      "request.dayOfWeek in [8]",
      "request.dayOfWeek in [1, 1, 2]",
      "request.dayOfWeek in [1, 'x']",
      'request.date >= "2026-02-31" && request.date <= "2026-03-01"',
      'request.date >= "2026-01-01" && request.date <= "2026-99-99"',
      'request.date >= "2026-02-29" && request.date <= "2026-03-01"',
      "cidrMatch(request.ip, [])",
      'cidrMatch(request.ip, ["not-an-ip"])',
      'cidrMatch(request.time, ["10.0.0.0/8"])',
      '!(cidrMatch(request.ip, ["10.0.0.0/8"]) && request.dayOfWeek in [1])',
      "request.hour >= ",
      "&&",
      "!",
      'request.time >= "09:00" &&',
      'request.date in ["2026-01-01"]',
      'request.ip matches "10.*"',
      "request.hour >= 9 && request.hour < 18; drop",
      // 尾部多出一段能单独成词的内容：不能只读前半段
      "request.hour >= 9 && request.hour < 18 request.dayOfWeek in [1]"
    ];
    for (const expression of unsupported) {
      expect(parseBasicCel(expression), expression).toBeNull();
    }
  });

  it("转回表单会改变语义的文本一律拒绝", () => {
    // 「且」连接的跨午夜两段永远不成立，不是「且」下可表达的区间
    expect(
      parseBasicCel('request.time >= "22:00" && request.time < "06:00"')
    ).toBeNull();
    // 「或」连接的一段区间恒成立，不是「或」下可表达的跨午夜时段
    expect(
      parseBasicCel('request.time >= "09:00" || request.time < "18:00"')
    ).toBeNull();
    expect(
      parseBasicCel('request.time >= "09:00" && request.time < "09:00"')
    ).toBeNull();
    expect(
      parseBasicCel(
        'request.date >= "2026-12-31" && request.date <= "2026-01-01"'
      )
    ).toBeNull();
    // 顶层「且」下嵌一个恒成立的「或」时段
    expect(
      parseBasicCel(
        'request.dayOfWeek in [1] && (request.time >= "09:00" || request.time < "18:00")'
      )
    ).toBeNull();
  });
});

describe("findBasicItemProblem / isBasicRulesComplete（基础表单完整性）", () => {
  it("每种条件项的未填完与自相矛盾", () => {
    expect(findBasicItemProblem(createEmptyBasicItem("DATE_RANGE"))).toBe(
      "请选择开始与结束日期"
    );
    expect(
      findBasicItemProblem({
        type: "DATE_RANGE",
        startDate: "2026-02-29",
        endDate: "2026-03-01"
      })
    ).toBe("请选择开始与结束日期");
    expect(
      findBasicItemProblem({
        type: "DATE_RANGE",
        startDate: "2024-02-29",
        endDate: "2024-03-01"
      })
    ).toBeNull();
    expect(
      findBasicItemProblem({
        type: "DATE_RANGE",
        startDate: "2026-12-31",
        endDate: "2026-01-01"
      })
    ).toBe("结束日期不能早于开始日期");
    expect(findBasicItemProblem(createEmptyBasicItem("TIME_RANGE"))).toBe(
      "请选择开始与结束时间"
    );
    expect(
      findBasicItemProblem({
        type: "TIME_RANGE",
        startTime: "09:00",
        endTime: "09:00"
      })
    ).toBe("开始与结束时间不能相同");
    expect(
      findBasicItemProblem({
        type: "TIME_RANGE",
        startTime: "9:00",
        endTime: "18:00"
      })
    ).toBe("请选择开始与结束时间");
    expect(findBasicItemProblem(createEmptyBasicItem("DAY_OF_WEEK"))).toBe(
      "请至少选择一个星期"
    );
    expect(findBasicItemProblem(createEmptyBasicItem("IP_WHITELIST"))).toBe(
      "请至少添加一个 IP 或网段"
    );
    expect(findBasicItemProblem(createEmptyBasicItem("IP_BLACKLIST"))).toBe(
      "请至少添加一个 IP 或网段"
    );
    for (const item of [
      DATE_RANGE,
      WORK_HOURS,
      NIGHT,
      WEEKDAYS,
      WHITELIST,
      BLACKLIST
    ]) {
      expect(findBasicItemProblem(item)).toBeNull();
    }
  });

  it("至少一个条件项且全部完整才算完整", () => {
    expect(isBasicRulesComplete(createEmptyBasicRules())).toBe(false);
    expect(
      isBasicRulesComplete({ logic: "AND", items: [DATE_RANGE, WEEKDAYS] })
    ).toBe(true);
    expect(
      isBasicRulesComplete({
        logic: "AND",
        items: [DATE_RANGE, createEmptyBasicItem("IP_WHITELIST")]
      })
    ).toBe(false);
  });
});

describe("isValidCidrInput（T-PERM-109 基础形态校验）", () => {
  it("should accept legit literals and prefixes", () => {
    for (const v of [
      "10.1.2.3",
      "0.0.0.0/0",
      "10.0.0.0/8",
      "192.168.1.0/32",
      "2001:db8::/32",
      "::1/128"
    ]) {
      expect(isValidCidrInput(v)).toBe(true);
    }
  });

  it("should enforce IPv6 structure and ASCII digits（外评 P2-2）", () => {
    // 结构非法但字符集合法的 IPv6 拒绝；合法结构（压缩/全组/v4 映射尾）保持
    expect(isValidCidrInput(":::/64")).toBe(false);
    expect(isValidCidrInput("::")).toBe(true);
    expect(isValidCidrInput("::1")).toBe(true);
    expect(isValidCidrInput("1:2:3:4:5:6:7:8:9")).toBe(false);
    // codex sol r2 P2-2：zone 一律拒绝（无 zone 匹配语义 + 解析平台相关），
    // 旧「fe80::1%eth0 合法」断言随之翻转（与 Java 单源同步）
    expect(isValidCidrInput("fe80::1%eth0/10")).toBe(false);
    expect(isValidCidrInput("fe80::1%1/10")).toBe(false);
    expect(isValidCidrInput("::ffff:192.168.1.0%1/120")).toBe(false);
    // 全角数字拒绝（JS \d 仅 ASCII，锁行为）
    expect(isValidCidrInput("１.２.３.４/24")).toBe(false);
    expect(isValidCidrInput("10.0.0.0/２４")).toBe(false);
  });

  it("should reject IPv4 tail not at address end (codex sol r2 P2-2)", () => {
    // 压缩左侧出现 v4 点分尾 = 不在整地址末位，Java/TS 双侧拒绝（对齐 JDK 数值语义）
    expect(isValidCidrInput("1.2.3.4::/64")).toBe(false);
    expect(isValidCidrInput("1.2.3.4::5:6/64")).toBe(false);
    // 末位 v4 尾保持合法（压缩右侧末组 / 无压缩第 8 组）
    expect(isValidCidrInput("::1.2.3.4")).toBe(true);
    expect(isValidCidrInput("1:2:3:4:5:6:1.2.3.4/96")).toBe(true);
  });

  it("should reject negative/over-family/signed prefixes and hostname forms", () => {
    for (const v of [
      "192.168.0.0/-1",
      "10.0.0.0/-100",
      "192.168.0.0/33",
      "2001:db8::/129",
      "10.0.0.0/+8",
      "10.0.0.0/ 8",
      "10.0.0.0/8x",
      "10.0.0.0/",
      "10.0.0.256/24",
      "evil.example.com/24",
      "not-an-ip",
      ""
    ]) {
      expect(isValidCidrInput(v)).toBe(false);
    }
  });
});
