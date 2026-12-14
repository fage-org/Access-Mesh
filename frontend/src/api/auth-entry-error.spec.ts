/**
 * 认证入口失败文案回归（T-ACCESS-182）：租户登录、平台登录与图形验证码入口的页面层提示。
 *
 * 背景：后端为登录/验证码/令牌入口加了防爆破限流——超限返回 HTTP 429 + code 10912 + Retry-After，
 * 限流依赖不可用 fail-closed 返回 HTTP 503；同时登录改为「先判锁再验密」，锁定期内无论密码对错
 * 都返回 10004。租户登录页此前对非 2xx 直接显示 axios 默认文案
 * （「Request failed with status code 429」），对用户无信息量。
 *
 * 锁住的性质：429/503 有专门的页面提示与重试引导；业务失败仍透出后端文案（10004 锁定、10003 停用）；
 * 任何形态都不透出 axios 默认错误串；两个登录页的登录与验证码入口都接到了这条文案出口。
 *
 * 页面接线按脚本语法树断言（当前测试环境为 node，无组件挂载能力）：调用必须落在失败处理分支里、
 * 处理的就是该分支 catch 到的 error、文案作为 message() 的实参——只出现同形文本不算接上。
 *
 * 验证码刷新：被限流拒绝（HTTP 429，或限流器不可用的 HTTP 503 + 信封码 503）的请求没有进入业务处理、
 * 后端没有消费验证码——登录页保留当前验证码不重拉；其余失败（验证码已被消费，或无法确定）照常刷新。
 * 验证码拉取失败时 captchaId 已失效，旧图片必须清掉。
 */
import ts from "typescript";
import { describe, it, expect, beforeAll } from "vitest";
import {
  AUTH_ENTRY_UNAVAILABLE_MESSAGE,
  RequestError,
  authEntryErrorMessage,
  isRateLimitRejection
} from "./_envelope";

/** axios 非 2xx 错误形态（纯对象等价构造，关键字段 duck-type） */
function httpError(
  status: number,
  options: {
    code?: number;
    message?: string;
    retryAfter?: string;
  } = {}
) {
  return {
    message: `Request failed with status code ${status}`,
    response: {
      status,
      headers:
        options.retryAfter === undefined
          ? {}
          : { "retry-after": options.retryAfter },
      data: { code: options.code, message: options.message }
    }
  };
}

const LOCKED_MESSAGE = "登录失败次数过多，账号已临时锁定，请30分钟后重试";
const DISABLED_MESSAGE = "用户已停用";

describe("authEntryErrorMessage（T-ACCESS-182 认证入口失败文案）", () => {
  it("登录限流：HTTP 429 + Retry-After → 限流提示带等待秒数", () => {
    expect(
      authEntryErrorMessage(
        httpError(429, {
          code: 10912,
          message: "请求过于频繁，请稍后重试",
          retryAfter: "30"
        }),
        "login",
        "登录失败"
      )
    ).toBe("登录尝试过于频繁，请在 30 秒后重试");
  });

  it("验证码限流：HTTP 429 + Retry-After → 主语是验证码获取", () => {
    expect(
      authEntryErrorMessage(
        httpError(429, { retryAfter: "5" }),
        "captcha",
        "验证码获取失败"
      )
    ).toBe("验证码获取过于频繁，请在 5 秒后重试");
  });

  it("读不到 Retry-After（跨域未暴露该头）：退回不带秒数的限流提示", () => {
    expect(authEntryErrorMessage(httpError(429), "login", "登录失败")).toBe(
      "登录尝试过于频繁，请稍后重试"
    );
    expect(
      authEntryErrorMessage(
        {
          message: "Request failed with status code 429",
          response: { status: 429 }
        },
        "captcha",
        "验证码获取失败"
      )
    ).toBe("验证码获取过于频繁，请稍后重试");
  });

  it.each(["soon", "0", "-5", "1.5", "", "Wed, 21 Oct 2026 07:28:00 GMT"])(
    "Retry-After 非正整数（%s）：视为读不到",
    retryAfter => {
      expect(
        authEntryErrorMessage(
          httpError(429, { retryAfter }),
          "login",
          "登录失败"
        )
      ).toBe("登录尝试过于频繁，请稍后重试");
    }
  );

  it("Retry-After 头名大小写不敏感", () => {
    const error = {
      message: "Request failed with status code 429",
      response: { status: 429, headers: { "Retry-After": "12" } }
    };
    expect(authEntryErrorMessage(error, "login", "登录失败")).toBe(
      "登录尝试过于频繁，请在 12 秒后重试"
    );
  });

  it("业务码 10912：HTTP 200 经 unwrap 抛出的 RequestError（没有 response）同样按限流提示", () => {
    const limited = new RequestError("请求过于频繁，请稍后重试", {
      appCode: 10912,
      kind: "business"
    });
    expect(authEntryErrorMessage(limited, "login", "登录失败")).toBe(
      "登录尝试过于频繁，请稍后重试"
    );
    expect(authEntryErrorMessage(limited, "captcha", "验证码获取失败")).toBe(
      "验证码获取过于频繁，请稍后重试"
    );
  });

  it("认证服务不可用：HTTP 503 优先后端文案，无文案回落固定提示", () => {
    expect(
      authEntryErrorMessage(
        httpError(503, { code: 503, message: "认证服务暂不可用，请稍后重试" }),
        "login",
        "登录失败"
      )
    ).toBe("认证服务暂不可用，请稍后重试");
    expect(
      authEntryErrorMessage(httpError(503), "captcha", "验证码获取失败")
    ).toBe(AUTH_ENTRY_UNAVAILABLE_MESSAGE);
  });

  it("临时锁定（10004）：透出后端文案——先判锁后验密，锁定期内密码对错都是锁定提示", () => {
    const tenant = new RequestError(LOCKED_MESSAGE, {
      appCode: 10004,
      kind: "business"
    });
    const platform = new RequestError("账号已锁定", {
      appCode: 10004,
      kind: "business"
    });
    expect(authEntryErrorMessage(tenant, "login", "登录失败")).toBe(
      LOCKED_MESSAGE
    );
    expect(authEntryErrorMessage(platform, "login", "登录失败")).toBe(
      "账号已锁定"
    );
  });

  it("停用（10003）：透出后端文案（停用提示仍只在密码正确后出现）", () => {
    const disabled = new RequestError(DISABLED_MESSAGE, {
      appCode: 10003,
      kind: "business"
    });
    expect(authEntryErrorMessage(disabled, "login", "登录失败")).toBe(
      DISABLED_MESSAGE
    );
  });

  it("其余业务错与网络错沿既有口径：透出 message", () => {
    const captcha = new RequestError("验证码错误", {
      appCode: 10901,
      kind: "business"
    });
    expect(authEntryErrorMessage(captcha, "login", "登录失败")).toBe(
      "验证码错误"
    );
    expect(
      authEntryErrorMessage(new Error("Network Error"), "login", "登录失败")
    ).toBe("Network Error");
  });

  it("其余非 2xx 无 body 文案：回落 fallback，不透出 axios 默认串", () => {
    expect(authEntryErrorMessage(httpError(500), "login", "登录失败")).toBe(
      "登录失败"
    );
    expect(
      authEntryErrorMessage(
        httpError(403, { message: "来源不可信" }),
        "login",
        "登录失败"
      )
    ).toBe("来源不可信");
  });

  it("非 Error 值（null / 字符串）：fallback，不抛错", () => {
    expect(authEntryErrorMessage(null, "login", "登录失败")).toBe("登录失败");
    expect(authEntryErrorMessage("cancel", "captcha", "验证码获取失败")).toBe(
      "验证码获取失败"
    );
  });
});

/** 一次 authEntryErrorMessage(...) 调用的接线事实。 */
type Wiring = {
  /** 入口类型实参（不是字符串字面量时为 null） */
  kind: string | null;
  /** 所在失败处理分支绑定的错误变量名；不在 catch 子句或 .catch(回调) 里时为 null */
  handler: string | null;
  /** 传给文案函数的第一个实参 */
  errorArg: string;
  /** 文案是否直接作为 message() 的第一个实参（返回值没有被丢弃） */
  toast: boolean;
};

/** 接上的形态：处理的就是该分支 catch 到的 error，文案交给 message()。 */
const WIRED = { errorArg: "error", handler: "error", toast: true };

/** .vue 的脚本段：接线只发生在脚本里，模板不参与。 */
function scriptOf(page: string): string {
  const start = page.indexOf(">") + 1;
  return page.slice(start, page.indexOf("</script>", start));
}

function parseScript(script: string, file: string) {
  return ts.createSourceFile(
    file,
    script,
    ts.ScriptTarget.Latest,
    true,
    ts.ScriptKind.TS
  );
}

/** 节点内对指定函数的全部调用（按语法树识别，注释与字符串里的同形文本不算）。 */
function callsInside(root: ts.Node, callee: string): ts.CallExpression[] {
  const found: ts.CallExpression[] = [];
  const visit = (node: ts.Node) => {
    if (
      ts.isCallExpression(node) &&
      ts.isIdentifier(node.expression) &&
      node.expression.text === callee
    ) {
      found.push(node);
    }
    ts.forEachChild(node, visit);
  };
  visit(root);
  return found;
}

/** 失败处理分支节点：catch 子句，或传给 .catch(…) 的回调。 */
type FailureHandler = ts.CatchClause | ts.ArrowFunction | ts.FunctionExpression;

/** 调用所在失败处理分支的语法节点：catch 子句，或传给 .catch(…) 的回调；都不在则 null。 */
function failureHandlerOf(call: ts.Node): FailureHandler | null {
  for (let node: ts.Node = call; node.parent; node = node.parent) {
    const ancestor = node.parent;
    if (ts.isCatchClause(ancestor)) {
      return ancestor;
    }
    const passedToCatch =
      (ts.isArrowFunction(node) || ts.isFunctionExpression(node)) &&
      ts.isCallExpression(ancestor) &&
      ts.isPropertyAccessExpression(ancestor.expression) &&
      ancestor.expression.name.text === "catch" &&
      ancestor.arguments[0] === node;
    if (passedToCatch) {
      // 上面的守卫条件已确认 node 是箭头函数或函数表达式
      return node as FailureHandler;
    }
  }
  return null;
}

/** 失败处理分支绑定的错误变量名。 */
function handlerBinding(handler: FailureHandler | null): string | null {
  if (!handler) return null;
  return ts.isCatchClause(handler)
    ? (handler.variableDeclaration?.name.getText() ?? null)
    : (handler.parameters[0]?.name.getText() ?? null);
}

function isToastText(call: ts.CallExpression): boolean {
  const toast = call.parent;
  return (
    ts.isCallExpression(toast) &&
    ts.isIdentifier(toast.expression) &&
    toast.expression.text === "message" &&
    toast.arguments[0] === call
  );
}

/** 文案出口调用的接线事实。 */
function wiringsOf(source: ts.SourceFile): Wiring[] {
  return callsInside(source, "authEntryErrorMessage").map(call => {
    const [errorArg, kindArg] = call.arguments;
    return {
      kind: kindArg && ts.isStringLiteral(kindArg) ? kindArg.text : null,
      handler: handlerBinding(failureHandlerOf(call)),
      errorArg: errorArg?.getText() ?? "",
      toast: isToastText(call)
    };
  });
}

/** 节点内是否有把空串赋给某个 `.value` 的赋值（验证码拉取失败时清空旧图片）。 */
function clearsAValue(root: ts.Node): boolean {
  let cleared = false;
  const visit = (node: ts.Node) => {
    if (
      ts.isBinaryExpression(node) &&
      node.operatorToken.kind === ts.SyntaxKind.EqualsToken &&
      ts.isPropertyAccessExpression(node.left) &&
      node.left.name.text === "value" &&
      ts.isStringLiteral(node.right) &&
      node.right.text === ""
    ) {
      cleared = true;
    }
    ts.forEachChild(node, visit);
  };
  visit(root);
  return cleared;
}

describe("isRateLimitRejection（被限流拒绝的请求没有消费验证码）", () => {
  it("超限 HTTP 429：是", () => {
    expect(isRateLimitRejection(httpError(429, { code: 10912 }))).toBe(true);
  });

  it("限流器不可用 HTTP 503 + 信封码 503：是", () => {
    expect(
      isRateLimitRejection(
        httpError(503, { code: 503, message: "认证服务暂不可用，请稍后重试" })
      )
    ).toBe(true);
  });

  it.each<[string, unknown]>([
    [
      "租户门禁暂不可用（503，验证码已被消费）",
      httpError(503, { code: 11113, message: "租户状态尚未就绪，请稍后重试" })
    ],
    ["网关层 503（无信封码）", httpError(503)],
    [
      "业务失败（RequestError 10005）",
      new RequestError("账号或密码错误", { appCode: 10005, kind: "business" })
    ],
    ["网络错误", new Error("Network Error")],
    ["空值", null]
  ])("%s：否，照常刷新验证码", (_label, error) => {
    expect(isRateLimitRejection(error)).toBe(false);
  });
});

describe("登录页接线（T-ACCESS-182）", () => {
  const pages: [string, string][] = [
    ["租户登录页", "../views/login/index.vue"],
    ["平台登录页", "../views/platform/login.vue"]
  ];
  const scripts = new Map<string, ts.SourceFile>();

  beforeAll(async () => {
    const { readFileSync } = await import("node:fs");
    const { resolve } = await import("node:path");
    for (const [, relative] of pages) {
      scripts.set(
        relative,
        parseScript(
          scriptOf(readFileSync(resolve(__dirname, relative), "utf-8")),
          relative
        )
      );
    }
  });

  it.each<[string, string]>(pages)(
    "%s的登录与验证码入口都经 authEntryErrorMessage 取文案并提示",
    (name, relative) => {
      const source = scripts.get(relative);
      if (!source) throw new Error(`未读取到 ${relative} 的脚本`);

      const wirings = wiringsOf(source);
      for (const [kind, entry] of [
        ["login", "登录"],
        ["captcha", "验证码"]
      ] as const) {
        expect(
          wirings.find(wiring => wiring.kind === kind),
          `${name}的${entry}入口未接到认证入口文案`
        ).toEqual({ ...WIRED, kind });
      }
    }
  );

  it.each<[string, string]>(pages)(
    "%s：限流拒绝不重拉验证码，验证码拉取失败清空旧图片",
    (name, relative) => {
      const source = scripts.get(relative);
      if (!source) throw new Error(`未读取到 ${relative} 的脚本`);

      const messageCalls = callsInside(source, "authEntryErrorMessage");
      const messageCallOf = (kind: "login" | "captcha") =>
        messageCalls.find(call => {
          const [, kindArg] = call.arguments;
          return (
            !!kindArg && ts.isStringLiteral(kindArg) && kindArg.text === kind
          );
        });
      const loginHandler = failureHandlerOf(messageCallOf("login") as ts.Node);
      const captchaHandler = failureHandlerOf(
        messageCallOf("captcha") as ts.Node
      );
      if (!loginHandler || !captchaHandler) {
        throw new Error(`${name}的文案调用不在失败处理分支里`);
      }
      // 被限流拒绝时后端没有消费验证码：登录失败分支必须按 isRateLimitRejection 分流，不重拉
      expect(
        callsInside(loginHandler, "isRateLimitRejection").map(call =>
          call.arguments[0]?.getText()
        ),
        `${name}的登录失败分支未按「是否被限流拒绝」对验证码刷新分流`
      ).toEqual(["error"]);
      // 验证码拉取失败时 captchaId 已失效：旧图片必须清掉，否则看着有图、提交却无效
      expect(
        clearsAValue(captchaHandler),
        `${name}的验证码拉取失败分支未清空旧图片`
      ).toBe(true);
    }
  );

  it.each<[string, string]>([
    [
      "调用只出现在注释里",
      '// message(authEntryErrorMessage(error, "login", "登录失败"));'
    ],
    [
      "调用不在失败处理分支里",
      'const text = authEntryErrorMessage(error, "login", "登录失败");'
    ],
    [
      "文案返回值被丢弃",
      [
        "} catch (error) {",
        '  authEntryErrorMessage(error, "login", "登录失败");',
        '  message("登录失败");',
        "}"
      ].join("\n")
    ]
  ])("接线识别自证：%s 不算接上", (_, snippet) => {
    // 这几种形态按源码文本匹配都会判通过，语法树识别逐个拒绝
    expect(snippet).toMatch(/authEntryErrorMessage\(\s*error,\s*"login",/);
    expect(wiringsOf(parseScript(snippet, "snippet.ts"))).not.toContainEqual({
      ...WIRED,
      kind: "login"
    });
  });

  it("接线识别自证：处理的不是该分支 catch 到的 error 不算接上", () => {
    const snippet = [
      "} catch (error) {",
      '  message(authEntryErrorMessage(null, "login", "登录失败"));',
      "}"
    ].join("\n");

    expect(wiringsOf(parseScript(snippet, "snippet.ts"))).not.toContainEqual({
      ...WIRED,
      kind: "login"
    });
  });
});
