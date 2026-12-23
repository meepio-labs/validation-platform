package meepio.reconcile.server.approval;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.model.Models.CheckSpec;
import meepio.reconcile.api.model.Models.ExecutorSpec;
import meepio.reconcile.api.model.Models.RuleMode;
import meepio.reconcile.api.model.Models.ScenePlan;
import meepio.reconcile.api.model.Models.ValidationType;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.server.config.ValidationServerConfiguration;
import meepio.reconcile.server.config.ValidationServerProperties;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.store.Database;
import org.junit.Test;

/** 验证发布审批扩展点的默认行为和计划发布入口的强制调用。 */
public final class PublishApprovalTest {
  /** 本地联调模式允许管理员直接发布，不产生伪审批单。 */
  @Test
  public void directModeAllowsPublish() {
    new DirectPublishApprovalService().requireApproved(approval());
  }

  /** 强制审批开启但没有外部实现时发布失败，不能静默降级为直接发布。 */
  @Test
  public void requiredModeRejectsWithoutProvider() {
    try {
      new RequiredPublishApprovalService().requireApproved(approval());
      fail("Expected rejection");
    } catch (ProtocolException e) {
      assertEquals(503, e.status);
    }
  }

  /** 配置装配根据required选择直接发布或强制审批实现。 */
  @Test
  public void configurationSelectsApprovalProvider() {
    ValidationServerConfiguration configuration = new ValidationServerConfiguration();
    ValidationServerProperties disabled = new ValidationServerProperties();
    disabled.getApproval().setRequired(false);
    assertSame(
        DirectPublishApprovalService.class,
        configuration.publishApprovalService(disabled).getClass());

    ValidationServerProperties required = new ValidationServerProperties();
    required.getApproval().setRequired(true);
    assertSame(
        RequiredPublishApprovalService.class,
        configuration.publishApprovalService(required).getClass());
  }

  /** 计划发布入口必须先调用审批服务；审批拒绝时计划不能落库。 */
  @Test
  public void publishEntrypointCallsApprovalBeforePersistence() {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    ValidationService service = new ValidationService(db, () -> 1000L);
    RejectingApprovalService approvals = new RejectingApprovalService();
    service.setPublishApprovals(approvals);
    ScenePlan plan = plan();
    try {
      service.registerScene("admin", plan);
      fail("Expected approval rejection");
    } catch (ProtocolException e) {
      assertEquals(403, e.status);
    }
    assertEquals("admin", approvals.seen.principal);
    assertEquals(plan.appId, approvals.seen.appId);
    assertEquals(plan.sceneId, approvals.seen.sceneId);
    assertEquals(plan.planId, approvals.seen.planId);
    assertEquals(Json.digest(plan), approvals.seen.contentDigest);
    assertEquals(0, countPlans(db));
  }

  /** 构造最小合法双边比较计划，避免审批测试依赖具体业务规则。 */
  private ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "APPROVAL_TEST";
    p.planId = "approval-test-1";
    p.validationType = ValidationType.PAIR_COMPARE;
    p.evidenceTimeoutMs = 1000;
    p.sources.put("BASELINE", "trade-source");
    p.sources.put("CANDIDATE", "trade-source");
    ExecutorSpec executor = new ExecutorSpec();
    executor.executorRef = "platform";
    executor.principal = "platform";
    p.executors.put("platform", executor);
    CheckSpec check = new CheckSpec();
    check.checkId = "same";
    check.mode = RuleMode.FIELD_COMPARE;
    check.ruleType = "EQ";
    check.params =
        Json.read(
            "{\"left\":{\"side\":\"BASELINE\",\"path\":\"/value\"},"
                + "\"right\":{\"side\":\"CANDIDATE\",\"path\":\"/value\"}}",
            JsonNode.class);
    p.checks.add(check);
    return p;
  }

  /** 构造审批请求测试对象。 */
  private PublishApproval approval() {
    PublishApproval approval = new PublishApproval();
    approval.principal = "admin";
    approval.appId = "trade-source";
    approval.sceneId = "APPROVAL_TEST";
    approval.planId = "approval-test-1";
    approval.contentDigest = "digest";
    approval.expectedRevision = 1;
    return approval;
  }

  /** 直接查询计划表，验证审批拒绝时发布事务没有写入任何场景计划。 */
  private int countPlans(Database db) {
    return db.tx(
        c -> {
          try (java.sql.PreparedStatement statement =
              c.prepareStatement("SELECT COUNT(*) FROM scene_plan");
              java.sql.ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getInt(1);
          }
        });
  }

  /** 模拟外部审批未通过；记录平台传出的发布对象。 */
  private static final class RejectingApprovalService implements PublishApprovalService {
    private PublishApproval seen;

    @Override
    public void requireApproved(PublishApproval request) {
      this.seen = request;
      throw new ProtocolException(403, "Approval rejected");
    }
  }
}
