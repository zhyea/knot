/**
 * 固定并发度的批处理池（纯逻辑，可脱离组件单测）。
 *
 * <p>多维验证要一次跑十几条预设用例：串行太慢，{@code Promise.all} 全量并发又会把网关和上游
 * 同时压满（还容易被限流，反而把「失败」造出来）。本池固定 N 条在飞，一条结束立刻补下一条。</p>
 *
 * <p>⭐ 中止语义：收到 abort 后**不再派发新任务**，已在飞的任务由 worker 自己观察 signal 收尾
 * （抽屉里就是中止在途 XHR）。已经发出的请求无法撤回，所以这里不假装「取消即清空」。</p>
 */
export interface RunWithConcurrencyOptions {
  /** 并发度，默认 3；小于 1 会被纠正为 1 */
  limit?: number;
  /** 中止信号：置位后停止派发后续任务 */
  signal?: AbortSignal;
  /** 单条任务落地的回调（用于逐条刷新进度） */
  onSettled?: (index: number) => void;
}

export interface RunWithConcurrencyResult {
  /** 真正执行完（含失败）的任务数 */
  completed: number;
  /** 因中止而未派发的任务数 */
  skipped: number;
  /** 首个抛出的错误（worker 全部正常时为空） */
  error: unknown;
}

/**
 * 按固定并发度执行任务。
 *
 * @param items  待处理条目
 * @param worker 单条处理函数（**失败请自行捕获**；抛出的错误会先让所有在飞任务收尾再上抛）
 */
export async function runWithConcurrency<T>(
  items: readonly T[],
  worker: (item: T, index: number) => Promise<void>,
  options: RunWithConcurrencyOptions = {}
): Promise<RunWithConcurrencyResult> {
  const limit = Math.max(1, Math.floor(options.limit ?? 3));
  const total = items.length;
  let cursor = 0;
  let completed = 0;
  const errors: unknown[] = [];

  async function drain(): Promise<void> {
    while (true) {
      if (options.signal?.aborted) {
        return;
      }
      const index = cursor;
      cursor += 1;
      if (index >= total) {
        return;
      }
      try {
        await worker(items[index], index);
      } catch (error) {
        errors.push(error);
      }
      completed += 1;
      options.onSettled?.(index);
    }
  }

  const runners: Promise<void>[] = [];
  const width = Math.min(limit, total);
  for (let i = 0; i < width; i += 1) {
    runners.push(drain());
  }
  // allSettled：一条任务抛错不能让其它在飞任务变成游离 promise（drain 内部已捕获，这里只是兜底）
  await Promise.allSettled(runners);
  return { completed, skipped: total - completed, error: errors[0] };
}
