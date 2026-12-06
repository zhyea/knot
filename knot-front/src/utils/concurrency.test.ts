import {describe, expect, it, vi} from "vitest";
import {runWithConcurrency} from "@/utils/concurrency";

/**
 * 并发池的边界都在这里钉住：并发度上限、结果不丢、中止后不再派发。
 * 这三条任何一条错了，多维验证要么压满网关，要么把「没跑」显示成「成功」。
 */
describe("runWithConcurrency", () => {
  it("并发度不超过上限，且每条都执行一次", async () => {
    let inFlight = 0;
    let peak = 0;
    const seen: number[] = [];

    const result = await runWithConcurrency(
      [0, 1, 2, 3, 4, 5, 6],
      async (item) => {
        inFlight += 1;
        peak = Math.max(peak, inFlight);
        seen.push(item);
        await new Promise((resolve) => setTimeout(resolve, 1));
        inFlight -= 1;
      },
      {limit: 3}
    );

    expect(peak).toBe(3);
    expect(seen.sort((a, b) => a - b)).toEqual([0, 1, 2, 3, 4, 5, 6]);
    expect(result.completed).toBe(7);
    expect(result.skipped).toBe(0);
  });

  it("worker 抛错不吞掉后续任务，错误在全部收尾后返回", async () => {
    const done: number[] = [];
    const result = await runWithConcurrency(
      [0, 1, 2],
      async (item) => {
        if (item === 1) {
          throw new Error("boom");
        }
        done.push(item);
      },
      {limit: 2}
    );

    expect(done).toEqual([0, 2]);
    expect(result.completed).toBe(3);
    expect((result.error as Error).message).toBe("boom");
  });

  it("中止后不再派发新任务，未派发的计入 skipped", async () => {
    const controller = new AbortController();
    const started: number[] = [];

    const result = await runWithConcurrency(
      [0, 1, 2, 3, 4],
      async (item) => {
        started.push(item);
        if (item === 0) {
          controller.abort();
        }
      },
      {limit: 1, signal: controller.signal}
    );

    expect(started).toEqual([0]);
    expect(result.completed).toBe(1);
    expect(result.skipped).toBe(4);
  });

  it("并发度非法值纠正为 1", async () => {
    let inFlight = 0;
    let peak = 0;
    await runWithConcurrency(
      [0, 1],
      async () => {
        inFlight += 1;
        peak = Math.max(peak, inFlight);
        await Promise.resolve();
        inFlight -= 1;
      },
      {limit: 0}
    );
    expect(peak).toBe(1);
  });

  it("每条落地都回调一次（用于逐条刷新进度）", async () => {
    const settled = vi.fn();
    await runWithConcurrency([0, 1, 2], async () => Promise.resolve(), {limit: 2, onSettled: settled});
    expect(settled).toHaveBeenCalledTimes(3);
    expect(settled.mock.calls.map((call) => call[0]).sort()).toEqual([0, 1, 2]);
  });

  it("空列表直接返回，不派发", async () => {
    const worker = vi.fn();
    const result = await runWithConcurrency([], worker);
    expect(worker).not.toHaveBeenCalled();
    expect(result).toEqual({completed: 0, skipped: 0, error: undefined});
  });
});
