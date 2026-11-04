import { describe, expect, it, vi } from "vitest";
import { mergeSelected, useRemotePagedOptions } from "./remoteOptions";

describe("useRemotePagedOptions", () => {
  it("search 换词回到第 1 页并携带 keyword/pageSize 取数", async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValue({ items: [1], total: 41, hasNext: true });
    const opts = useRemotePagedOptions<number>(fetcher);

    opts.pageNum.value = 3;
    opts.search("华东");

    expect(fetcher).toHaveBeenCalledWith({
      keyword: "华东",
      pageNum: 1,
      pageSize: 20
    });
  });

  it("翻页受 hasNext 与第 1 页边界约束", async () => {
    const fetcher = vi.fn();
    const opts = useRemotePagedOptions<number>(fetcher, { pageSize: 20 });
    opts.hasNext.value = false;

    opts.nextPage();
    expect(opts.pageNum.value).toBe(1);

    opts.hasNext.value = true;
    opts.nextPage();
    expect(opts.pageNum.value).toBe(2);

    opts.prevPage();
    expect(opts.pageNum.value).toBe(1);

    opts.prevPage();
    expect(opts.pageNum.value).toBe(1);
  });

  it("旧请求结果不回写：换词后慢的旧响应被代际废弃", async () => {
    let resolveOld: (v: {
      items: number[];
      total: number;
      hasNext: boolean;
    }) => void = () => {};
    const oldPromise = new Promise<{
      items: number[];
      total: number;
      hasNext: boolean;
    }>(r => {
      resolveOld = r;
    });
    const fetcher = vi
      .fn()
      .mockImplementationOnce(() => oldPromise)
      .mockImplementationOnce(() =>
        Promise.resolve({ items: [9], total: 1, hasNext: false })
      );
    const opts = useRemotePagedOptions<number>(fetcher);

    void opts.load();
    opts.search("新词");
    await vi.waitFor(() => expect(opts.items.value).toEqual([9]));

    resolveOld({ items: [1, 2, 3], total: 99, hasNext: true });
    await vi.waitFor(() => expect(opts.loading.value).toBe(false));
    expect(opts.items.value).toEqual([9]);
    expect(opts.total.value).toBe(1);
    expect(opts.hasNext.value).toBe(false);
  });

  it("失败不清空当前页数据（反馈走 onError 回调）；reset 作废在途请求", async () => {
    const onError = vi.fn();
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce({ items: [1], total: 1, hasNext: false })
      .mockRejectedValueOnce(new Error("boom"));
    const opts = useRemotePagedOptions<number>(fetcher, { onError });

    await opts.load();
    expect(opts.items.value).toEqual([1]);

    // load 失败 rethrow（供翻页调用方回滚页码），此处接住验证数据保留
    await opts.load().catch(() => undefined);
    expect(onError).toHaveBeenCalledWith(expect.any(Error));
    expect(opts.items.value).toEqual([1]);

    opts.reset();
    expect(opts.items.value).toEqual([]);
    expect(opts.pageNum.value).toBe(1);
    expect(opts.keyword.value).toBe("");
  });

  it("翻页失败回滚页码到与保留数据一致（codex 外评 P2）", async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce({ items: [1], total: 21, hasNext: true })
      .mockRejectedValueOnce(new Error("boom"));
    const opts = useRemotePagedOptions<number>(fetcher);

    await opts.load();
    opts.nextPage();
    expect(opts.pageNum.value).toBe(2);
    await vi.waitFor(() => expect(opts.loading.value).toBe(false));
    // 失败回滚：页码回到 1，与保留的第 1 页数据一致
    expect(opts.pageNum.value).toBe(1);
    expect(opts.items.value).toEqual([1]);
  });

  it("翻页失败被新请求接管时不回滚（回滚仅限最新代际）", async () => {
    let rejectPage2: (reason?: unknown) => void = () => {};
    const page2Promise = new Promise<{
      items: number[];
      total: number;
      hasNext: boolean;
    }>((_, rej) => {
      rejectPage2 = rej;
    });
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce({ items: [1], total: 21, hasNext: true })
      .mockImplementationOnce(() => page2Promise) // 第 2 页挂起
      .mockResolvedValueOnce({ items: [9], total: 21, hasNext: false });
    const opts = useRemotePagedOptions<number>(fetcher);

    await opts.load();
    opts.nextPage(); // → 2，挂起
    opts.search("新词"); // 接管：页 1、代际+1
    await vi.waitFor(() => expect(opts.items.value).toEqual([9]));
    rejectPage2(new Error("late-boom")); // 迟到失败
    await vi.waitFor(() => expect(opts.loading.value).toBe(false));
    // 新请求已接管页码，迟到失败不回滚
    expect(opts.pageNum.value).toBe(1);
    expect(opts.items.value).toEqual([9]);
  });

  it("交错翻页：后发失败回滚到最后成功页而非前一乐观页（T-FE-081 类推，旧实现回到 2 必失败）", async () => {
    let resolvePage2: (v: {
      items: number[];
      total: number;
      hasNext: boolean;
    }) => void = () => {};
    const page2Promise = new Promise<{
      items: number[];
      total: number;
      hasNext: boolean;
    }>(res => {
      resolvePage2 = res;
    });
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce({ items: [1], total: 31, hasNext: true }) // 第 1 页成功
      .mockImplementationOnce(() => page2Promise) // A：nextPage → 2（慢）
      .mockRejectedValueOnce(new Error("boom")); // B：nextPage → 3 失败
    const opts = useRemotePagedOptions<number>(fetcher);

    await opts.load(); // 第 1 页成功（保留数据所在页=1）
    void opts.nextPage(); // A 在途（乐观页 2）
    opts.nextPage(); // B 接管（乐观页 3）→ 立即失败
    await vi.waitFor(() => expect(opts.loading.value).toBe(false));
    // B 失败回滚到最后成功页 1；旧实现回滚到快照 prev=2（A 的乐观页）
    expect(opts.pageNum.value).toBe(1);

    resolvePage2({ items: [2], total: 31, hasNext: true }); // A 迟到成功：代际废弃
    await vi.waitFor(() => expect(opts.loading.value).toBe(false));
    expect(opts.pageNum.value).toBe(1);
    expect(opts.items.value).toEqual([1]); // 保留第 1 页数据
  });
});

describe("mergeSelected", () => {
  const keyOf = (n: number) => String(n);

  it("已选不在当前页的补尾，页内重复不重复渲染", () => {
    const selected = new Map([
      ["2", 2],
      ["5", 5]
    ]);
    expect(mergeSelected([1, 2, 3], selected, keyOf)).toEqual([1, 2, 3, 5]);
  });

  it("已选为空时保持当前页原样", () => {
    expect(mergeSelected([1, 2], new Map(), keyOf)).toEqual([1, 2]);
  });
});
