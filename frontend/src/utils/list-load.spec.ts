/**
 * 列表加载 composable 回归（T-FE-051）：
 * latest-wins 请求代际守卫（迟到成功/迟到失败均丢弃、副作用仅最新触发）、
 * 失败保留旧数据 + message 提示 + loading 复位 + error 标记、
 * 分页层 total 回写 / onSearch 回第 1 页 / 失败保留数据与 total。
 * 并发时序用受控 promise（defer）确定性表达，禁裸 sleep 余量。
 */
import { defer, flush } from "@/test-support/async";
import { describe, it, expect, vi, beforeEach } from "vitest";

const mockMessage = vi.fn();

vi.mock("@/utils/message", () => ({
  message: (...args: unknown[]) => mockMessage(...args)
}));

import { useListLoad, usePagedList } from "./list-load";

describe("useListLoad（T-FE-051 通用列表层）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("并发 A(慢)→B(快)→B 回→A 回：终态=B，A 被丢弃，loading 复位；load 返回值区分最新/迟到", async () => {
    const a = defer<string[]>();
    const b = defer<string[]>();
    const calls: Array<ReturnType<typeof defer<string[]>>> = [a, b];
    let i = 0;
    const { list, loading, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher: () => calls[i++].promise
    });

    const pA = load(); // A
    const pB = load(); // B
    b.resolve(["B"]);
    await flush();
    expect(list.value).toEqual(["B"]);
    await expect(pB).resolves.toBe(true); // 最新请求成功

    a.resolve(["A"]); // 迟到响应：静默丢弃
    await flush();
    expect(list.value).toEqual(["B"]);
    await expect(pA).resolves.toBe(false); // 迟到请求被丢弃
    expect(loading.value).toBe(false);
  });

  it("迟到失败丢弃：不弹错、不清数据（旧分叉实现会误报误清）", async () => {
    const a = defer<string[]>();
    const b = defer<string[]>();
    const calls = [a, b];
    let i = 0;
    const { list, loading, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher: () => calls[i++].promise
    });

    load();
    load();
    b.resolve(["B"]);
    await flush();
    a.reject(new Error("stale A failed"));
    await flush();

    expect(list.value).toEqual(["B"]);
    expect(loading.value).toBe(false);
    expect(mockMessage).not.toHaveBeenCalled();
  });

  it("最新请求失败：提示后端文案、旧数据保留、error 标记、loading 复位", async () => {
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockResolvedValueOnce(["旧数据"])
      .mockRejectedValueOnce(new Error("服务器开小差"));
    const { list, loading, error, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher
    });

    await load();
    expect(list.value).toEqual(["旧数据"]);

    await load(); // 失败
    expect(mockMessage).toHaveBeenCalledWith("服务器开小差", {
      type: "error"
    });
    expect(list.value).toEqual(["旧数据"]); // 保留旧数据，不清空
    expect(loading.value).toBe(false);
    expect(error.value).toBe("服务器开小差");
  });

  it("非 2xx（axios 形态 response.data.message）：提示后端 body 文案而非 fallback/默认串", async () => {
    const fetcher = vi.fn<() => Promise<string[]>>().mockRejectedValue({
      message: "Request failed with status code 403",
      response: { status: 403, data: { message: "无访问权限" } }
    });
    const { error, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher
    });

    await load();
    expect(mockMessage).toHaveBeenCalledWith("无访问权限", { type: "error" });
    expect(error.value).toBe("无访问权限");
  });

  it("error 标记在下次加载成功后清除", async () => {
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockRejectedValueOnce("down")
      .mockResolvedValue(["新数据"]);
    const { error, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher
    });

    await load();
    expect(error.value).toBe("加载测试列表失败");
    await load();
    expect(error.value).toBeNull();
  });

  it("onLoaded 副作用仅最新请求触发（迟到响应不触发）", async () => {
    const a = defer<string[]>();
    const b = defer<string[]>();
    const calls = [a, b];
    let i = 0;
    const onLoaded = vi.fn();
    const { load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher: () => calls[i++].promise,
      onLoaded
    });

    load();
    load();
    b.resolve(["B"]);
    await flush();
    a.resolve(["A"]);
    await flush();

    expect(onLoaded).toHaveBeenCalledTimes(1);
    expect(onLoaded).toHaveBeenCalledWith(["B"]);
  });

  it("onLoaded 回调抛错：数据已回写、不弹加载失败、load 返 true（claude 外评 P3：旧形态走取数失败分支必失败）", async () => {
    const { list, error, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher: async () => ["新数据"],
      onLoaded: () => {
        throw new Error("callback bug");
      }
    });

    const ok = await load();
    expect(ok).toBe(true); // 取数与回写已成功——旧形态此处 false
    expect(list.value).toEqual(["新数据"]);
    expect(mockMessage).not.toHaveBeenCalled(); // 旧形态弹「callback bug」
    expect(error.value).toBeNull(); // 旧形态置位 error
  });

  it("onLatestFailure 仅最新代失败触发：迟到失败已被代际丢弃不触发（T-FE-081 层契约）", async () => {
    const a = defer<string[]>();
    const b = defer<string[]>();
    const onLatestFailure = vi.fn();
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockImplementationOnce(() => a.promise)
      .mockImplementationOnce(() => b.promise)
      .mockRejectedValueOnce(new Error("最新失败"));
    const { load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      onLatestFailure
    });

    load(); // A
    load(); // B
    b.resolve(["B"]);
    await flush();
    a.reject(new Error("迟到失败")); // 代际丢弃：不触发
    await flush();
    expect(onLatestFailure).not.toHaveBeenCalled();

    await load(); // 最新失败：触发一次
    expect(onLatestFailure).toHaveBeenCalledTimes(1);
  });
});

describe("useListLoad 上下文绑定（T-FE-059）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("为不同上下文取数：load() 发起即清空旧上下文数据，成功后回写新上下文（旧实现保留 A 数据必失败）", async () => {
    let ctx = "A";
    const b = defer<string[]>();
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockResolvedValueOnce(["A1"])
      .mockImplementationOnce(() => b.promise);
    const { list, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      contextKey: () => ctx
    });

    await load();
    expect(list.value).toEqual(["A1"]);

    ctx = "B";
    load();
    // 发起即清空：旧上下文数据不得在新上下文下可写——旧实现此处仍 ["A1"]
    expect(list.value).toEqual([]);

    b.resolve(["B1"]);
    await flush();
    expect(list.value).toEqual(["B1"]);
  });

  it("切上下文后加载失败：保持空集并提示（旧实现保留 A 数据必失败——F011 形态）", async () => {
    let ctx = "A";
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockResolvedValueOnce(["A1"])
      .mockRejectedValueOnce(new Error("B 上下文加载失败"));
    const { list, error, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      contextKey: () => ctx
    });

    await load();
    ctx = "B";
    await load(); // 失败

    expect(list.value).toEqual([]);
    expect(error.value).toBe("B 上下文加载失败");
    expect(mockMessage).toHaveBeenCalledWith("B 上下文加载失败", {
      type: "error"
    });
  });

  it("null 是合法上下文值：null 已加载 → 切具体值取数失败保持空集（旧实现哨兵归一残留必失败）", async () => {
    let ctx: string | null = null;
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockResolvedValueOnce(["全部组织行"])
      .mockRejectedValueOnce(new Error("组织 5 加载失败"));
    const { list, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      contextKey: () => ctx
    });

    await load(); // null（全组织）成功加载
    expect(list.value).toEqual(["全部组织行"]);

    ctx = "5";
    await load(); // 失败

    expect(list.value).toEqual([]);
  });

  it("同上下文刷新失败：保留旧数据与既有交互（不制造额外损失）", async () => {
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockResolvedValueOnce(["A1"])
      .mockRejectedValueOnce(new Error("同上下文刷新失败"));
    const { list, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      contextKey: () => "A"
    });

    await load();
    await load(); // 失败

    expect(list.value).toEqual(["A1"]);
  });

  it("clear()：清空数据、作废在途请求（迟到成功不回写）、复位 loading、触发 onClear（旧实现无此面）", async () => {
    const a = defer<string[]>();
    const fetcher = vi
      .fn<() => Promise<string[]>>()
      .mockImplementation(() => a.promise);
    const onClear = vi.fn();
    const { list, loading, clear, load } = useListLoad<string>({
      errorText: "加载测试列表失败",
      fetcher,
      contextKey: () => "A",
      onClear
    });

    load();
    expect(loading.value).toBe(true);

    clear();
    expect(list.value).toEqual([]);
    expect(loading.value).toBe(false);
    expect(onClear).toHaveBeenCalledTimes(1);

    a.resolve(["A1"]); // clear 作废后的迟到成功：不得回写
    await flush();
    expect(list.value).toEqual([]);
  });

  it("usePagedList 上下文切换清空：tableData 清空且 total 归零（旧实现保留旧页数据与 total 必失败）", async () => {
    let ctx = 1;
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["u1"], total: 1 })
      .mockRejectedValueOnce(new Error("组织 2 成员加载失败"));
    const { tableData, pagination, onSearch } = usePagedList<string>({
      errorText: "加载测试分页失败",
      fetcher,
      contextKey: () => ctx
    });

    await onSearch();
    expect(pagination.total).toBe(1);

    ctx = 2;
    await onSearch(); // 失败

    expect(tableData.value).toEqual([]);
    expect(pagination.total).toBe(0);
  });
});

describe("usePagedList（T-FE-051 分页层）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("并发 A(慢)→B(快)：tableData 与 total 终态均取 B（B 回第 2 页场景）", async () => {
    const a = defer<{ items: string[]; total: number }>();
    const b = defer<{ items: string[]; total: number }>();
    const calls = [a, b];
    let i = 0;
    const { tableData, loading, pagination, loadTable } = usePagedList<string>({
      errorText: "加载测试分页失败",
      fetcher: () => calls[i++].promise
    });

    loadTable(); // A
    loadTable(); // B
    b.resolve({ items: ["B"], total: 42 });
    await flush();
    a.resolve({ items: ["A"], total: 7 });
    await flush();

    expect(tableData.value).toEqual(["B"]);
    expect(pagination.total).toBe(42);
    expect(loading.value).toBe(false);
  });

  it("同栈双 resolve（B 回后 A 立即 resolve、中间零 flush）：表格与 total 均取 B——total 随请求身份走 await 链（双轨评审 P3-1：共享 lastTotal 形态下 total=A 必失败）", async () => {
    type Page = { items: string[]; total: number };
    const a = defer<Page>();
    const b = defer<Page>();
    const calls: Array<ReturnType<typeof defer<Page>>> = [a, b];
    let i = 0;
    const { tableData, pagination, loadTable } = usePagedList<string>({
      errorText: "加载测试分页失败",
      fetcher: () => calls[i++].promise
    });

    const pA = loadTable(); // A（慢）
    const pB = loadTable(); // B（快）
    b.resolve({ items: ["B"], total: 42 });
    a.resolve({ items: ["A"], total: 7 }); // 同一同步栈、无宏任务边界
    await flush();

    expect(tableData.value).toEqual(["B"]);
    expect(pagination.total).toBe(42); // 共享变量形态下此处=7（A 的 total）→ 失败
    await expect(pB).resolves.toBe(true);
    await expect(pA).resolves.toBe(false);
  });

  it("onSearch 回第 1 页；翻页回调透传页码/页大小并回 1", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValue({ items: [], total: 0 });
    const { pagination, onSearch, onPageChange, onPageSizeChange } =
      usePagedList<string>({ errorText: "e", fetcher });

    pagination.page = 3;
    await onSearch();
    expect(fetcher).toHaveBeenLastCalledWith(1, 20); // initialSize 默认 20

    await onPageChange(5);
    expect(fetcher).toHaveBeenLastCalledWith(5, 20);

    await onPageSizeChange(50);
    expect(fetcher).toHaveBeenLastCalledWith(1, 50);
    expect(pagination.size).toBe(50);
  });

  it("加载失败：旧数据与旧 total 保留、loading 复位（成功后 total 才更新）", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["旧数据"], total: 30 })
      .mockRejectedValueOnce(new Error("第二次失败"));
    const { tableData, loading, pagination, loadTable } = usePagedList<string>({
      errorText: "加载测试分页失败",
      fetcher
    });

    await loadTable();
    await loadTable(); // 失败
    expect(tableData.value).toEqual(["旧数据"]);
    expect(pagination.total).toBe(30);
    expect(loading.value).toBe(false);
    expect(mockMessage).toHaveBeenCalledWith("第二次失败", { type: "error" });
  });
});

describe("usePagedList 分页身份一致性（T-FE-081）", () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it("翻页失败：page 恢复到保留数据所在页（旧实现停在 2、数据仍是第 1 页必失败）", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["p1"], total: 30 })
      .mockRejectedValueOnce(new Error("翻页失败"));
    const { tableData, pagination, onSearch, onPageChange } =
      usePagedList<string>({ errorText: "加载测试分页失败", fetcher });

    await onSearch(); // 第 1 页成功
    await onPageChange(2); // 失败

    expect(pagination.page).toBe(1); // 旧实现 2：页码与保留数据失配
    expect(pagination.size).toBe(20);
    expect(pagination.total).toBe(30);
    expect(tableData.value).toEqual(["p1"]);
  });

  it("改页大小失败：size 与 page 恢复到最后一次成功身份（旧实现 size=50、page=1 必失败）", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["p1"], total: 40 })
      .mockResolvedValueOnce({ items: ["p2"], total: 40 })
      .mockRejectedValueOnce(new Error("改大小失败"));
    const { tableData, pagination, onSearch, onPageChange, onPageSizeChange } =
      usePagedList<string>({ errorText: "加载测试分页失败", fetcher });

    await onSearch();
    await onPageChange(2); // 第 2 页成功（成功身份 page=2/size=20）
    await onPageSizeChange(50); // 失败

    expect(pagination.page).toBe(2); // 旧实现 1（复位页码后不恢复）
    expect(pagination.size).toBe(20); // 旧实现 50
    expect(tableData.value).toEqual(["p2"]);
    expect(pagination.total).toBe(40);
  });

  it("搜索复位失败：page 恢复到保留数据所在页（旧实现复位后停在 1 必失败）", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["p1"], total: 40 })
      .mockResolvedValueOnce({ items: ["p2"], total: 40 })
      .mockRejectedValueOnce(new Error("搜索失败"));
    const { tableData, pagination, onSearch, onPageChange } =
      usePagedList<string>({ errorText: "加载测试分页失败", fetcher });

    await onSearch();
    await onPageChange(2); // 第 2 页成功
    await onSearch(); // 失败

    expect(pagination.page).toBe(2); // 旧实现 1
    expect(tableData.value).toEqual(["p2"]);
    expect(pagination.total).toBe(40);
  });

  it("交错翻页：B 失败恢复到成功页，迟到的 A 成功不回写（旧实现 page 停在 3 必失败）", async () => {
    const a = defer<{ items: string[]; total: number }>();
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["p1"], total: 40 }) // 第 1 页成功
      .mockImplementationOnce(() => a.promise) // A：翻到 2（慢）
      .mockRejectedValueOnce(new Error("B 失败")); // B：翻到 3 失败
    const { tableData, pagination, onSearch, onPageChange } =
      usePagedList<string>({ errorText: "加载测试分页失败", fetcher });

    await onSearch();
    const pA = onPageChange(2); // A 在途（乐观页 2）
    const pB = onPageChange(3); // B 接管（乐观页 3）
    await pB; // B 失败且为最新代：恢复到成功身份 page=1

    expect(pagination.page).toBe(1); // 旧实现 3
    a.resolve({ items: ["p2"], total: 40 }); // A 迟到成功：代际丢弃不回写
    await flush();
    await pA;
    expect(tableData.value).toEqual(["p1"]);
    expect(pagination.page).toBe(1);
    expect(pagination.total).toBe(40);
  });

  it("上下文切换后失败：保持空数据与复位分页，不恢复旧上下文身份", async () => {
    let ctx = "A";
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockResolvedValueOnce({ items: ["A1"], total: 40 })
      .mockResolvedValueOnce({ items: ["A2"], total: 40 })
      .mockRejectedValueOnce(new Error("B 上下文失败"));
    const { tableData, pagination, onSearch, onPageChange } =
      usePagedList<string>({
        errorText: "加载测试分页失败",
        fetcher,
        contextKey: () => ctx
      });

    await onSearch();
    await onPageChange(2); // A 上下文第 2 页成功
    ctx = "B";
    await onSearch(); // 失败

    expect(tableData.value).toEqual([]);
    expect(pagination.page).toBe(1);
    expect(pagination.total).toBe(0);
  });

  it("首次加载失败：无成功身份可恢复，保持初始分页不报错", async () => {
    const fetcher = vi
      .fn<
        (
          page: number,
          size: number
        ) => Promise<{ items: string[]; total: number }>
      >()
      .mockRejectedValueOnce(new Error("首载失败"));
    const { tableData, pagination, loadTable } = usePagedList<string>({
      errorText: "加载测试分页失败",
      fetcher
    });

    await loadTable();

    expect(tableData.value).toEqual([]);
    expect(pagination.page).toBe(1);
    expect(pagination.size).toBe(20);
    expect(pagination.total).toBe(0);
  });
});
