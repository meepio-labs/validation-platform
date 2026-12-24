package meepio.reconcile.rocketmq;

import static org.junit.Assert.*;

import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.security.Signatures;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.engine.operator.RuleOperatorRegistry;
import meepio.reconcile.rocketmq.server.schedule.RocketMqScheduleListener;
import meepio.reconcile.rocketmq.server.schedule.RocketMqScheduleTransport;
import meepio.reconcile.server.schedule.PlatformWorker;
import meepio.reconcile.server.schedule.ScheduledWork;
import meepio.reconcile.server.schedule.WorkRetryPolicy;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.mapper.LifecycleMapper;
import meepio.reconcile.store.queue.DurableQueue;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.Message;
import org.junit.*;

/**
 * RocketMQ 可靠性演练。测试不连接真实 Broker，但使用 Apache 客户端消息对象、
 * 真实签名协议、真实 H2 事务和真实平台消费入口，验证生产确认、消费者崩溃、
 * 重复投递、毒消息、提前到达和发送预算耗尽后的行为。
 */
public class RocketMqReliabilityDrillTest {
  /** 演练专用平台签名密钥。 */
  private static final String SECRET = "drill-platform-signing-key";

  /** 每个用例独立的 H2 数据库，避免状态串扰。 */
  private Database db;

  /** 可手动推进的毫秒时钟，用于确定重试和到期边界。 */
  private AtomicLong now;

  /** 当前用例的平台事务入口。 */
  private ValidationService service;

  /** 平台后台工作器，每个用例结束时释放线程。 */
  private PlatformWorker worker;

  /** 演练用消息发送器，记录每次 Broker 确认并可在指定窗口模拟故障。 */
  private DrillTransport transport;

  /** 创建一个单边质量校验计划，内置 EXISTS 规则由平台执行。 */
  private ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_RELIABILITY";
    p.planId = "rocketmq-drill";
    p.validationType = ValidationType.SINGLE_VALIDATE;
    p.sources.put("CANDIDATE", p.appId);
    ExecutorSpec executor = new ExecutorSpec();
    executor.executorRef = "platform";
    executor.principal = "platform";
    executor.timeoutMs = 300000;
    p.executors.put("platform", executor);
    CheckSpec check = new CheckSpec();
    check.checkId = "allowed-present";
    check.validatorId = "BUILTIN";
    check.executorRef = "platform";
    check.ruleType = "EXISTS";
    check.required = true;
    check.params = Json.tree(Collections.singletonMap("actualPath", "/results/CANDIDATE/result/allowed"));
    p.checks.add(check);
    return p;
  }

  /** 构造固定业务键的一侧证据，保证同一用例内可以生成稳定实例。 */
  private EvidenceEvent evidence() {
    EvidenceEvent event = new EvidenceEvent();
    event.eventId = UUID.randomUUID().toString();
    event.appId = "trade-source";
    event.sceneId = "LIMIT_RELIABILITY";
    event.planId = "rocketmq-drill";
    event.runId = "run";
    event.matchKey = "limit-request";
    event.side = "CANDIDATE";
    event.result = Json.tree(Collections.singletonMap("allowed", true));
    event.input = Json.tree(Collections.singletonMap("requestedTimes", 1));
    event.evidence = Json.tree(Collections.singletonMap("usedTimes", 2));
    event.observedAt = now.get();
    return event;
  }

  /** 初始化独立数据库和 RocketMQ 调度模式。 */
  @Before
  public void setUp() {
    db = Database.driver("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema.sql");
    now = new AtomicLong(System.currentTimeMillis());
    service = new ValidationService(db, now::get, meepio.reconcile.server.schedule.SchedulingMode.ROCKETMQ);
    service.registerScene("admin", plan());
    transport = new DrillTransport();
    worker =
        new PlatformWorker(db, service, new RuleOperatorRegistry(), transport.transport())
            .retryPolicy(new WorkRetryPolicy(2, 100, 1000));
  }

  /** 释放线程池，数据库随测试进程自动回收。 */
  @After
  public void tearDown() {
    if (worker != null) worker.close();
  }

  /**
   * 场景一：Broker 已经确认，但平台在把待发项改成 DONE 前宕机。
   * 重启后同一个 eventId 会再次发送；消费者按任务状态幂等处理，不能重复报告。
   */
  @Test
  public void brokerConfirmThenProcessCrashRedeliversWithoutDuplicateResult() throws Exception {
    service.submitEvidence("trade-source", evidence());
    transport.failAfterAck = true;
    worker.publishScheduled(now.get());
    assertEquals(3, transport.messages.size());
    assertEquals(0, new DurableQueue(db).count("DONE"));

    now.addAndGet(1000);
    transport.failAfterAck = false;
    worker.publishScheduled(now.get());
    assertEquals(6, transport.messages.size());
    assertEquals(3, new DurableQueue(db).count("DONE"));

    RocketMqScheduleListener listener = new RocketMqScheduleListener(worker, SECRET, now::get);
    List<MessageExt> delivered = deliveredKind(transport.messages, ScheduledWork.Kind.DISPATCH);
    assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, listener.consumeMessage(delivered, null));
    // 模拟消费者处理成功后、ACK 前进程崩溃，Broker 会重投同一批消息。
    assertEquals(ConsumeConcurrentlyStatus.CONSUME_SUCCESS, listener.consumeMessage(delivered, null));
    assertEquals(1, checkCount());
    assertEquals(1, reportDigestCount());
  }

  /**
   * 场景二：Broker 一直没有确认。平台待发项按有限预算退避重试，
   * 预算耗尽进入 DEAD，不会伪装为已发送，也不会无限占用调度线程。
   */
  @Test
  public void brokerUnavailableExhaustsBudgetAndMarksDead() {
    service.submitEvidence("trade-source", evidence());
    transport.rejectBeforeAck = true;
    worker.publishScheduled(now.get());
    assertEquals(0, transport.messages.size());
    assertEquals(3, new DurableQueue(db).count("PENDING"));

    now.addAndGet(1000);
    worker.publishScheduled(now.get());
    assertEquals(0, transport.messages.size());
    assertEquals(3, new DurableQueue(db).count("DEAD"));
    assertEquals(0, new DurableQueue(db).count("PENDING"));
  }

  /**
   * 场景三：毒消息包括乱码、验签失败和 keys 不一致。
   * 它们都必须返回 RECONSUME_LATER，由 Broker 继续重试或进入死信，不能被误确认。
   */
  @Test
  public void poisonMessagesRequestRocketmqRetryInsteadOfFalseAck() {
    service.openCase("trade-source", evidence());
    RocketMqScheduleListener listener = new RocketMqScheduleListener(worker, SECRET, now::get);
    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        listener.consumeMessage(
            Collections.singletonList(
                messageExt("platform-dispatch", "not-json".getBytes(StandardCharsets.UTF_8), "bad")),
            null));

    SignedMessage invalid = new SignedMessage();
    invalid.principal = "platform";
    invalid.body = "{}";
    invalid.signature = "bad-signature";
    MessageExt wrongSignature =
        messageExt(
            "platform-dispatch",
            Json.write(invalid).getBytes(StandardCharsets.UTF_8),
            "bad-signature");
    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        listener.consumeMessage(Collections.singletonList(wrongSignature), null));

    ScheduledWork work = validCaseDeadline();
    SignedMessage signed = Signatures.sign("platform", SECRET, work);
    MessageExt wrongKey =
        messageExt(
            "platform-dispatch",
            Json.write(signed).getBytes(StandardCharsets.UTF_8),
            "wrong-key");
    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        listener.consumeMessage(Collections.singletonList(wrongKey), null));
    assertEquals(3, listener.failedBatches.get());
  }

  /**
   * 场景四：延迟消息提前到达。监听器必须请求重投，不能把还未截止的实例判为 MISSING；
   * 到达截止时间后处理一次，重复投递也保持同一终态。
   */
  @Test
  public void earlyDeadlineRetriesAndLaterExpirationIsIdempotent() {
    service.openCase("trade-source", evidence());
    String caseId = onlyCaseId();
    ScheduledWork work = validCaseDeadline();
    SignedMessage signed = Signatures.sign("platform", SECRET, work);
    MessageExt message =
        messageExt(
            "platform-deadline",
            Json.write(signed).getBytes(StandardCharsets.UTF_8),
            work.eventId);
    RocketMqScheduleListener listener = new RocketMqScheduleListener(worker, SECRET, now::get);

    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        listener.consumeMessage(Collections.singletonList(message), null));
    assertEquals("WAIT", caseStatus(caseId));

    now.set(work.executeAt);
    assertEquals(
        ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
        listener.consumeMessage(Collections.singletonList(message), null));
    assertEquals("MISSING", caseStatus(caseId));
    assertEquals(
        ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
        listener.consumeMessage(Collections.singletonList(message), null));
    assertEquals("MISSING", caseStatus(caseId));
    assertEquals(1, outcomeCount());
  }

  /** 构造合法实例到期事件，默认在当前时间之后五分钟到达。 */
  private ScheduledWork validCaseDeadline() {
    ScheduledWork work = new ScheduledWork();
    work.kind = ScheduledWork.Kind.CASE_DEADLINE;
    work.eventId = "case-deadline:" + onlyCaseId();
    work.caseId = onlyCaseId();
    work.executeAt = now.get() + 300000;
    return work;
  }

  /** 将平台构造的普通消息转换成 RocketMQ 消费回调使用的 MessageExt。 */
  private List<MessageExt> delivered(List<Message> source) {
    List<MessageExt> result = new ArrayList<>();
    for (Message message : source) result.add(copy(message));
    return result;
  }

  /** 按调度动作筛选消息，避免把未来截止事件混入本次消费者崩溃演练。 */
  private List<MessageExt> deliveredKind(List<Message> source, ScheduledWork.Kind kind) {
    List<MessageExt> result = new ArrayList<>();
    for (Message message : source) {
      SignedMessage signed =
          Json.read(new String(message.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
      ScheduledWork work = Json.read(signed.body, ScheduledWork.class);
      if (work.kind == kind) result.add(copy(message));
    }
    return result;
  }

  /** 构造消费端实际看到的扩展消息，保留 Topic、正文和消息键。 */
  private MessageExt messageExt(String topic, byte[] body, String key) {
    MessageExt message = new MessageExt();
    message.setTopic(topic);
    message.setBody(body);
    message.setKeys(key);
    return message;
  }

  /** 复制普通消息的核心字段，模拟 Broker 投递后的消息对象。 */
  private MessageExt copy(Message source) {
    return messageExt(source.getTopic(), source.getBody(), source.getKeys());
  }

  /** 读取本用例唯一实例编号，用于生成和验证到期事件。 */
  private String onlyCaseId() {
    return db.read(c -> {
      try (java.sql.Statement statement = c.createStatement();
           java.sql.ResultSet rows = statement.executeQuery("SELECT case_id FROM validation_case")) {
        assertTrue(rows.next());
        String id = rows.getString(1);
        assertFalse(rows.next());
        return id;
      } catch (java.sql.SQLException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  /** 读取实例当前状态，验证提前到达不会改变业务结论。 */
  private String caseStatus(String caseId) {
    return db.read(c -> {
      try (java.sql.PreparedStatement statement =
               c.prepareStatement("SELECT status FROM validation_case WHERE case_id=?")) {
        statement.setString(1, caseId);
        try (java.sql.ResultSet rows = statement.executeQuery()) {
          assertTrue(rows.next());
          return rows.getString(1);
        }
      } catch (java.sql.SQLException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  /** 统计规则结果行，重复消息不能额外产生规则结果。 */
  private int checkCount() {
    return countTable("validation_check_result");
  }

  /** 统计任务终态摘要行，重复报告只能保留一个稳定摘要。 */
  private int reportDigestCount() {
    return db.read(c -> {
      try (java.sql.Statement statement = c.createStatement();
           java.sql.ResultSet rows =
               statement.executeQuery("SELECT COUNT(*) FROM validation_task WHERE report_digest IS NOT NULL")) {
        rows.next();
        return rows.getInt(1);
      } catch (java.sql.SQLException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  /** 统计实例结果流水，重复到期投递不能产生多条历史结论。 */
  private int outcomeCount() {
    return countTable("validation_outcome");
  }

  /** 按表名统计行数，仅用于测试内的确定性断言。 */
  private int countTable(String table) {
    return db.read(c -> {
      try (java.sql.Statement statement = c.createStatement();
           java.sql.ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
        rows.next();
        return rows.getInt(1);
      } catch (java.sql.SQLException e) {
        throw new IllegalStateException(e);
      }
    });
  }

  /** 演练发送器：在确认后抛错模拟“已入 Broker、本地登记失败”的崩溃窗口。 */
  private static final class DrillTransport {
    /** 已获得 Broker 确认的消息。 */
    final List<Message> messages = new ArrayList<>();

    /** true 表示先真实确认再抛错，用于模拟确认后进程崩溃。 */
    boolean failAfterAck;

    /** true 表示发送前失败，用于模拟 Broker 不可用。 */
    boolean rejectBeforeAck;

    /** 返回符合平台内部调度接口的适配器。 */
    RocketMqScheduleTransport transport() {
      return new RocketMqScheduleTransport(
          (message, at) -> {
            if (rejectBeforeAck) throw new IllegalStateException("broker unavailable");
            messages.add(message);
            if (failAfterAck)
              throw new IllegalStateException("process crashed after broker ack");
          },
          "platform-dispatch",
          "platform-deadline",
          SECRET);
    }
  }
}
