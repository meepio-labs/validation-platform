package meepio.reconcile.server.schedule;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

/** 验证队列状态采样间隔的边界，避免后台线程被配置成忙循环或长期无观测。 */
public final class WorkSchedulingOptionsTest {
  /** 合法间隔随快照复制，Worker 启动后不会再读取可变配置对象。 */
  @Test
  public void snapshotCopiesQueueMetricsInterval() {
    WorkSchedulingOptions options = new WorkSchedulingOptions();
    options.setQueueMetricsIntervalMs(60000);
    assertEquals(60000, options.snapshot().getQueueMetricsIntervalMs());
  }

  /** 低于最小值直接拒绝启动，防止指标线程高频查询数据库。 */
  @Test
  public void rejectsBusyQueueMetricsInterval() {
    WorkSchedulingOptions options = new WorkSchedulingOptions();
    options.setQueueMetricsIntervalMs(999);
    try {
      options.snapshot();
      fail("Queue metrics interval must be at least one second");
    } catch (IllegalArgumentException expected) {
    }
  }
}
