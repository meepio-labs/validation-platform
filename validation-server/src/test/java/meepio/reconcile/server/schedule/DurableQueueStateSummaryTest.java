package meepio.reconcile.server.schedule;

import static org.junit.Assert.assertEquals;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.UUID;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.queue.DurableQueue;
import meepio.reconcile.store.queue.QueueClaimOptions;
import org.junit.Test;

/** 验证队列低频聚合一次返回数量和最老积压时间，避免监控抓取路径查库。 */
public final class DurableQueueStateSummaryTest {
  /** 两个待处理任务取最早可竞争时间，死信独立统计，DONE不进入队列观测。 */
  @Test
  public void summarizesCountsAndOldestNextClaimAt() throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    DurableQueue queue = new DurableQueue(db);
    db.tx(
        c -> {
          queue.enqueue(c, "DISPATCH", "old-pending", "{}", 1000L);
          return null;
        });
    db.tx(
        c -> {
          queue.enqueue(c, "DISPATCH", "future-pending", "{}", 5000L);
          return null;
        });
    db.tx(
        c -> {
          queue.enqueue(c, "DISPATCH", "dead-old", "{}", 2000L);
          return null;
        });
    db.tx(
        c -> {
          queue.enqueue(c, "DISPATCH", "done", "{}", 3000L);
          return null;
        });
    db.tx(
        c -> {
          updateState(c, "dead-old", "DEAD", 2000L);
          updateState(c, "done", "DONE", 0L);
          return null;
        });

    List<DurableQueue.StateSummary> summaries =
        queue.stateSummaries(QueueClaimOptions.DEFAULT);
    assertEquals(2, summaries.size());
    DurableQueue.StateSummary pending = summary(summaries, "PENDING");
    DurableQueue.StateSummary dead = summary(summaries, "DEAD");
    assertEquals(2L, pending.taskCount);
    assertEquals(1000L, pending.oldestNextClaimAt);
    assertEquals(1L, dead.taskCount);
    assertEquals(2000L, dead.oldestNextClaimAt);
  }

  /** 按固定状态查找聚合行；测试失败时给出明确断言而不是依赖SQL返回顺序。 */
  private static DurableQueue.StateSummary summary(
      List<DurableQueue.StateSummary> summaries, String state) {
    for (DurableQueue.StateSummary summary : summaries)
      if (state.equals(summary.state)) return summary;
    throw new AssertionError("Missing state summary: " + state);
  }

  /** 直接调整测试行状态，覆盖业务入队之外的DONE和DEAD终态。 */
  private static void updateState(Connection c, String id, String state, long nextClaimAt)
      throws Exception {
    try (PreparedStatement statement =
        c.prepareStatement(
            "UPDATE durable_work SET state=?, next_claim_at=? WHERE work_id=?")) {
      statement.setString(1, state);
      statement.setLong(2, nextClaimAt);
      statement.setString(3, id);
      assertEquals(1, statement.executeUpdate());
    }
  }
}
