package meepio.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.http.HttpJsonClient;
import meepio.reconcile.api.model.Models.*;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.designer.DesignService;
import meepio.reconcile.designer.model.DesignModels.*;
import meepio.reconcile.engine.operator.RuleOperatorRegistry;
import meepio.reconcile.server.approval.BuiltinPublishApprovalService;
import meepio.reconcile.server.config.ValidationServerProperties;
import meepio.reconcile.sdk.capture.DeliveryOptions;
import meepio.reconcile.server.ServerApplication;
import meepio.reconcile.server.model.ManagedDesignModels.*;
import meepio.reconcile.server.service.ManagedDesignService;
import meepio.reconcile.server.service.ValidationService;
import meepio.reconcile.spring.config.CollectionOptions;
import meepio.reconcile.spring.config.CollectionOptionsLoader;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.entity.ManagedRows.*;
import meepio.reconcile.store.mapper.ManagedMapper;
import meepio.reconcile.store.repository.RelationalStore;
import meepio.reconcile.web.security.AuthenticatedRoleContext;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.io.ByteArrayResource;

/** 真实MyBatis存储与HTTP管理闭环，验证并发、发布隔离、停用边界和可重复导出。 */
public class ManagedConfigTest {
  private Database db;
  private ValidationService validation;
  private ManagedDesignService management;
  private String url;

  @Before
  public void setup() {
    // 直连服务时模拟HTTP过滤器写入的可信角色，验证非字面量管理员主体也可通过服务层权限校验。
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.TENANT_ADMIN);
    url = "jdbc:h2:mem:managed-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    db = Database.driver(url, "sa", "");
    db.initialize("/schema.sql");
    validation = new ValidationService(db);
    management = new ManagedDesignService(db, validation);
  }

  @After
  public void tearDown() {
    // 清理ThreadLocal，避免测试线程复用时角色串扰。
    AuthenticatedRoleContext.clear();
  }

  private Design design() {
    try (Scanner s =
        new Scanner(getClass().getResourceAsStream("/designs/limit.json"), "UTF-8")
            .useDelimiter("\\A")) {
      return Json.read(s.next(), Design.class);
    }
  }

  private Preview preview(Design d) {
    Preview p = new DesignService(new RuleOperatorRegistry(), Collections.emptyMap()).preview(d);
    assertTrue(p.errors.toString(), p.valid);
    return p;
  }

  private Save save(Design d, long revision) {
    Save s = new Save();
    s.appId = d.plan.appId;
    s.sceneId = d.plan.sceneId;
    s.design = d;
    s.expectedRevision = revision;
    s.title = "限额限次";
    s.owner = "limit-owner";
    s.description = "验证限额限次判断";
    return s;
  }

  private Change change(Detail d) {
    Change c = new Change();
    c.appId = d.scene.appId;
    c.sceneId = d.scene.sceneId;
    c.expectedRevision = d.scene.revision;
    return c;
  }

  private Detail publish(Detail d) {
    Change c = change(d);
    Design saved = management.forPublish("admin", c);
    return management.publish("admin", c, saved, preview(saved));
  }

  private Export export(Detail... details) {
    Export e = new Export();
    for (Detail d : details) {
      Key k = new Key();
      k.appId = d.scene.appId;
      k.sceneId = d.scene.sceneId;
      e.scenes.add(k);
    }
    return e;
  }

  private interface CheckedAction {
    void run() throws Exception;
  }

  private void rejected(int status, CheckedAction action) {
    try {
      action.run();
      fail("expected " + status);
    } catch (ProtocolException e) {
      assertEquals(status, e.status);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  private Detail state(Detail d, String status) {
    State s = new State();
    s.appId = d.scene.appId;
    s.sceneId = d.scene.sceneId;
    s.expectedRevision = d.scene.revision;
    s.status = status;
    return management.state("admin", s);
  }

  /** 构造场景级生命周期策略请求；空值继承部署默认，0表示不归档。 */
  private LifecycleSave lifecycle(
      SceneRow scene, Long success, Long resolved, Long missing, String note) {
    LifecycleSave r = new LifecycleSave();
    r.appId = scene.appId;
    r.sceneId = scene.sceneId;
    r.expectedRevision = scene.revision;
    r.successRetentionMs = success;
    r.resolvedRetentionMs = resolved;
    r.missingRetentionMs = missing;
    r.note = note;
    return r;
  }

  private EvidenceEvent event(Detail d, String side, String match) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = UUID.randomUUID().toString();
    e.appId = d.scene.appId;
    e.sceneId = d.scene.sceneId;
    e.planId = d.scene.publishedPlanId;
    e.runId = "default";
    e.stage = "CALCULATION";
    e.side = side;
    e.matchKey = match;
    e.observedAt = 100;
    e.input = Json.tree(Collections.singletonMap("requestedTimes", 1));
    e.result = Json.read("{\"allowed\":true}", JsonNode.class);
    e.evidence = Json.read("{\"usedTimes\":4,\"limitTimes\":5}", JsonNode.class);
    return e;
  }

  /** 保存、发布与多场景下载均保留上下文通道，冲突必须拒绝。 */
  @Test
  public void propagationSurvivesPublishAndMergesAcrossScenes() throws Exception {
    Design first = design();
    meepio.reconcile.sdk.context.PropagationOptions.Channel channel =
        new meepio.reconcile.sdk.context.PropagationOptions.Channel();
    channel.mode = meepio.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT;
    channel.scenes.add(first.plan.sceneId);
    first.propagation.channels.put("limit-rpc", channel);
    Detail a = publish(management.save("admin", save(first, 0)));
    Design second = design();
    second.plan.sceneId = "LIMIT_CHECK_OTHER";
    second.plan.planId = "other-plan";
    second.points.forEach(p -> p.binding.bindingId = "other-" + p.binding.bindingId);
    second.propagation.channels.put("other-rpc", channel);
    Detail b = publish(management.save("admin", save(second, 0)));
    JsonNode combined = management.download("admin", export(a, b)).reconcile;
    CollectionOptions loaded =
        CollectionOptionsLoader.load(new ByteArrayResource(Json.write(combined).getBytes("UTF-8")));
    assertEquals(2, loaded.propagation.channels.size());
    assertEquals(
        meepio.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT,
        loaded.propagation.channels.get("limit-rpc").mode);
    second = Json.copy(b.design, Design.class);
    second.plan.planId = "other-plan-next";
    second.propagation.channels.put(
        "limit-rpc", new meepio.reconcile.sdk.context.PropagationOptions.Channel());
    Detail conflict = publish(management.save("admin", save(second, b.scene.revision)));
    rejected(409, () -> management.download("admin", export(a, conflict)));
  }

  /** 内置审批流必须冻结申请快照，禁止申请人自审，批准后原子发布同一内容。 */
  @Test
  public void builtinApprovalPublishesFrozenSnapshot() {
    BuiltinPublishApprovalService approvals = new BuiltinPublishApprovalService(db);
    validation.setPublishApprovals(approvals);
    ValidationServerProperties properties = new ValidationServerProperties();
    properties.getApproval().setMode(ValidationServerProperties.ApprovalMode.BUILTIN);
    management =
        new ManagedDesignService(db, validation, approvals, properties);
    Detail draft = management.save("admin", save(design(), 0));
    Change c = change(draft);
    rejected(409, () -> management.publish("admin", c, draft.design, preview(draft.design)));

    ApprovalSubmit submit = new ApprovalSubmit();
    submit.appId = draft.scene.appId;
    submit.sceneId = draft.scene.sceneId;
    submit.expectedRevision = draft.scene.revision;
    submit.note = "发布限额限次场景";
    ApprovalRow approval =
        management.submitApproval("applicant", submit, draft.design, preview(draft.design));
    assertEquals("PENDING", approval.status);
    assertEquals("applicant", approval.applicant);

    ApprovalDecision self = new ApprovalDecision();
    self.approvalKey = approval.approvalKey;
    self.action = "APPROVE";
    self.note = "申请人不能自审";
    rejected(403, () -> management.decideApproval("applicant", self));

    ApprovalDecision approve = new ApprovalDecision();
    approve.approvalKey = approval.approvalKey;
    approve.action = "APPROVE";
    approve.note = "审批通过";
    Detail published = management.decideApproval("approver", approve);
    assertEquals("ACTIVE", published.scene.status);
    assertEquals(approval.designKey, published.scene.publishedKey);
    db.read(
        connection -> {
          ApprovalRow row = db.mapper(ManagedMapper.class).approval(approval.approvalKey);
          assertEquals("APPROVED", row.status);
          assertEquals("approver", row.approver);
          assertTrue(row.publishedAt > 0);
          return null;
        });
  }

  /** 场景在申请后继续保存会推进并发序号，旧审批单不能发布已变化的草稿。 */
  @Test
  public void builtinApprovalRejectsSnapshotAfterSceneChanges() {
    BuiltinPublishApprovalService approvals = new BuiltinPublishApprovalService(db);
    validation.setPublishApprovals(approvals);
    ValidationServerProperties properties = new ValidationServerProperties();
    properties.getApproval().setMode(ValidationServerProperties.ApprovalMode.BUILTIN);
    management =
        new ManagedDesignService(db, validation, approvals, properties);
    Detail draft = management.save("admin", save(design(), 0));
    ApprovalSubmit submit = new ApprovalSubmit();
    submit.appId = draft.scene.appId;
    submit.sceneId = draft.scene.sceneId;
    submit.expectedRevision = draft.scene.revision;
    management.submitApproval("applicant", submit, draft.design, preview(draft.design));

    Design changed = Json.copy(draft.design, Design.class);
    changed.plan.planId = draft.design.plan.planId + "-changed";
    Detail next = management.save("applicant", save(changed, draft.scene.revision));
    ApprovalQuery query = new ApprovalQuery();
    query.status = "PENDING";
    List<ApprovalRow> pending = management.listApprovals("admin", query).items;
    assertEquals(1, pending.size());
    ApprovalDecision decision = new ApprovalDecision();
    decision.approvalKey = pending.get(0).approvalKey;
    decision.action = "APPROVE";
    decision.note = "草稿已变化";
    rejected(409, () -> management.decideApproval("approver", decision));
    assertEquals(next.scene.revision, management.get("admin", change(next)).scene.revision);
  }

  @Test
  public void exactDraftRoundTripAndReopenWithFlatFields() {
    Design d = design();
    meepio.reconcile.sdk.context.PropagationOptions.Channel channel =
        new meepio.reconcile.sdk.context.PropagationOptions.Channel();
    channel.mode = meepio.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT;
    channel.scenes.add(d.plan.sceneId);
    d.propagation.channels.put("limit-rpc", channel);
    d.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    d.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    d.workerThreads = 3;
    d.queueCapacity = 123;
    d.sendTimeoutMs = 987;
    d.shutdownTimeoutMs = 321;
    d.points.get(0).binding.observedAtPath = "/args/0/observedAt";
    d.points.get(0).method = "io.example.Limit#old(java.lang.String)";
    d.plan.checks.get(0).params =
        Json.read("{\"script\":\"return true\",\"nested\":{\"value\":9}}", JsonNode.class);
    d.plan.checks.get(1).params = Json.read("{\"script\":null}", JsonNode.class);
    d.plan.checks.get(2).params = null;
    Fixture f = new Fixture();
    f.name = "次数边界";
    f.samples.put("CANDIDATE", d.points.get(1).sample);
    f.expected.put("TIMES_CORRECT", CheckStatus.PASS);
    d.fixtures.add(f);
    Detail saved = management.save("admin", save(d, 0));
    assertEquals(Json.digest(d), Json.digest(saved.design));
    assertNull(saved.scene.publishedKey);
    assertTrue(saved.unpublishedChanges);
    Database reopened = Database.driver(url, "sa", "");
    Detail loaded =
        new ManagedDesignService(reopened, new ValidationService(reopened))
            .get("admin", change(saved));
    assertEquals(Json.digest(d), Json.digest(loaded.design));
    ManagedMapper mapper = db.mapper(ManagedMapper.class);
    db.read(
        c -> {
          DesignRow root = mapper.design(saved.scene.draftKey);
          assertEquals("SYNC", root.deliveryMode);
          assertEquals(123, root.queueCapacity);
          assertNull(root.reconcileJson);
          assertEquals("return true", mapper.rules(root.designKey).get(0).scriptContent);
          assertFalse(
              Json.read(mapper.rules(root.designKey).get(0).expressionJson, JsonNode.class)
                  .has("script"));
          assertEquals("/args/0/observedAt", mapper.captures(root.designKey).get(0).observedAtPath);
          return null;
        });
  }

  @Test
  public void publishDraftEditAndHistoryRestoreKeepFrozenArtifact() throws Exception {
    Detail first = management.save("admin", save(design(), 0));
    Detail released = publish(first);
    assertFalse(released.unpublishedChanges);
    JsonNode original = management.download("admin", export(released)).reconcile;
    Design edit = Json.copy(released.design, Design.class);
    edit.sampleRate = .7;
    edit.plan.evidenceTimeoutMs++;
    Detail saved = management.save("admin", save(edit, released.scene.revision));
    assertEquals("ACTIVE", saved.scene.status);
    assertTrue(saved.unpublishedChanges);
    assertEquals(original, management.download("admin", export(saved)).reconcile);
    rejected(409, () -> publish(saved));
    assertEquals(saved.scene.revision, management.get("admin", change(saved)).scene.revision);
    Restore r = new Restore();
    r.appId = saved.scene.appId;
    r.sceneId = saved.scene.sceneId;
    r.expectedRevision = saved.scene.revision;
    r.historyRevision = first.scene.revision;
    Detail restored = management.restore("admin", r);
    assertEquals(original, management.download("admin", export(restored)).reconcile);
    assertEquals(released.scene.publishedKey, restored.scene.publishedKey);
    assertEquals(.1, restored.design.sampleRate, 0);
    History h = new History();
    h.appId = r.appId;
    h.sceneId = r.sceneId;
    assertEquals(4, management.history("admin", h).size());
    r.historyRevision = released.scene.revision;
    JsonNode artifact = Json.tree(management.historical("admin", r)).path("reconcile");
    assertEquals(original, artifact);
    CollectionOptions config =
        CollectionOptionsLoader.load(new ByteArrayResource(Json.write(original).getBytes("UTF-8")));
    assertEquals(2, config.bindings.size());
    assertEquals(.1, config.bindings.get(0).sampleRate, 0);
  }

  /** 场景生命周期策略独立保存，写历史并使用并发序号防止旧页面覆盖。 */
  @Test
  public void sceneLifecyclePolicyIsVersionedAndAudited() {
    Detail d = management.save("admin", save(design(), 0));
    SceneRow saved =
        management.saveLifecycle(
            "admin", lifecycle(d.scene, 0L, 86400000L, null, "按场景差异化保留"));
    assertEquals(0L, saved.successRetentionMs.longValue());
    assertEquals(86400000L, saved.resolvedRetentionMs.longValue());
    assertNull(saved.missingRetentionMs);
    assertEquals(d.scene.revision + 1, saved.revision);
    SceneRow current = management.lifecycle("admin", change(d));
    assertEquals(saved.revision, current.revision);
    assertEquals(0L, current.successRetentionMs.longValue());
    History h = new History();
    h.appId = d.scene.appId;
    h.sceneId = d.scene.sceneId;
    HistoryRow history = management.history("admin", h).get(0);
    assertEquals("LIFECYCLE", history.operation);
    assertEquals(saved.revision, history.revision);
    rejected(
        409,
        () ->
            management.saveLifecycle(
                "admin", lifecycle(d.scene, null, null, null, "使用旧序号提交")));
    try {
      management.saveLifecycle("admin", lifecycle(saved, -1L, null, null, "非法保留期"));
      fail("负数保留期必须拒绝");
    } catch (IllegalArgumentException expected) {
      assertEquals("成功类保留期必须为空、0或正毫秒数", expected.getMessage());
    }
  }

  @Test
  public void newPlanPublishesAtomicallyAndStalePreviewCannotCommit() {
    Detail r = publish(management.save("admin", save(design(), 0)));
    Design d = r.design;
    d.plan.planId = "limit-next";
    d.plan.evidenceTimeoutMs = 60000;
    Detail draft = management.save("admin", save(d, r.scene.revision));
    Change stale = change(draft);
    Design checked = management.forPublish("admin", stale);
    Preview p = preview(checked);
    draft.design.sampleRate = .8;
    Detail latest = management.save("admin", save(draft.design, draft.scene.revision));
    rejected(409, () -> management.publish("admin", stale, checked, p));
    db.read(
        c -> {
          assertNull(
              new RelationalStore(db)
                  .plan(Json.digest(Arrays.asList(d.plan.appId, d.plan.sceneId, "limit-next"))));
          return null;
        });
    Detail published = publish(latest);
    assertEquals("limit-next", published.scene.publishedPlanId);
    assertEquals(
        .8,
        management
            .download("admin", export(published))
            .reconcile
            .at("/bindings/0/sampleRate")
            .asDouble(),
        0);
  }

  @Test
  public void pauseOfflineRejectNewCasesButAllowExistingAndDuplicates() {
    Detail active = publish(management.save("admin", save(design(), 0)));
    EvidenceEvent baseline = event(active, "BASELINE", "before-pause");
    validation.submitEvidence("trade-source", baseline);
    Detail paused = state(active, "PAUSED");
    assertEquals(
        0,
        management
            .download("admin", export(paused))
            .reconcile
            .at("/bindings/0/sampleRate")
            .asDouble(),
        0);
    rejected(
        409,
        () -> validation.submitEvidence("trade-source", event(active, "BASELINE", "new-case")));
    assertEquals("DUPLICATE", validation.submitEvidence("trade-source", baseline).status);
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "CANDIDATE", "before-pause"))
            .status);
    Detail stillPaused = publish(paused);
    assertEquals("PAUSED", stillPaused.scene.status);
    Detail resumed = state(stillPaused, "ACTIVE");
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "BASELINE", "before-offline"))
            .status);
    Detail offline = state(resumed, "OFFLINE");
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "CANDIDATE", "before-offline"))
            .status);
    rejected(409, () -> state(offline, "ACTIVE"));
    rejected(409, () -> management.save("admin", save(offline.design, offline.scene.revision)));
    rejected(
        409, () -> validation.openCase("trade-source", event(active, "BASELINE", "after-offline")));
  }

  @Test
  public void legacyPlansStillAcceptTrafficAndPublishedRouteIsManaged() {
    Design d = design();
    Preview p = preview(d);
    validation.registerScene("admin", p.plan);
    Detail fake = new Detail();
    fake.scene = new SceneRow();
    fake.scene.appId = d.plan.appId;
    fake.scene.sceneId = d.plan.sceneId;
    fake.scene.publishedPlanId = d.plan.planId;
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(fake, "BASELINE", "legacy")).status);
    Detail published = management.publishLegacy("admin", d, p);
    assertEquals("ACTIVE", published.scene.status);
    assertEquals(1, management.list("admin", new Query()).items.size());
    d.sampleRate = .7;
    rejected(409, () -> management.publishLegacy("admin", d, preview(d)));
  }

  @Test
  public void concurrentEditorsCannotOverwriteAndListPaginates() throws Exception {
    Detail first = management.save("admin", save(design(), 0));
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<Boolean>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        final int index = i;
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  Design d = Json.copy(first.design, Design.class);
                  d.sampleRate = .2 + index * .1;
                  try {
                    management.save("admin", save(d, first.scene.revision));
                    return true;
                  } catch (ProtocolException e) {
                    assertEquals(409, e.status);
                    return false;
                  }
                }));
      }
      start.countDown();
      int success = 0;
      for (Future<Boolean> f : futures) if (f.get(10, TimeUnit.SECONDS)) success++;
      assertEquals(1, success);
    } finally {
      executor.shutdownNow();
    }
    for (int i = 0; i < 4; i++) {
      Design d = design();
      d.plan.sceneId = "LIMIT_" + i;
      management.save("admin", save(d, 0));
    }
    Query q = new Query();
    q.appId = "trade-source";
    q.limit = 2;
    Set<String> keys = new HashSet<>();
    Page page;
    do {
      page = management.list("admin", q);
      for (SceneRow s : page.items) assertTrue(keys.add(s.sceneKey));
      q.after = page.next;
    } while (q.after != null);
    assertEquals(5, keys.size());
    q.sceneId = "LIMIT_2";
    q.after = null;
    assertEquals(1, management.list("admin", q).items.size());
    q.appId = "unrelated";
    assertEquals(0, management.list("admin", q).items.size());
  }

  @Test
  public void copiedSceneIndependentAndMergeRejectsConflicts() {
    Detail a = publish(management.save("admin", save(design(), 0)));
    Copy copy = new Copy();
    copy.appId = a.scene.appId;
    copy.sceneId = a.scene.sceneId;
    copy.expectedRevision = a.scene.revision;
    copy.targetAppId = a.scene.appId;
    copy.targetSceneId = "LIMIT_COPY";
    copy.targetPlanId = "copy-plan";
    Detail b = management.copy("admin", copy);
    assertNull(b.scene.publishedKey);
    assertEquals("DRAFT", b.scene.status);
    assertNotEquals(
        a.design.points.get(0).binding.bindingId, b.design.points.get(0).binding.bindingId);
    b = publish(b);
    assertEquals(4, management.download("admin", export(a, b)).reconcile.path("bindings").size());
    rejected(409, () -> management.copy("admin", copy));
    b.design.queueCapacity++;
    Detail edited = management.save("admin", save(b.design, b.scene.revision));
    Detail changed = publish(edited);
    rejected(409, () -> management.download("admin", export(a, changed)));
    assertEquals(a.scene.publishedKey, management.get("admin", change(a)).scene.publishedKey);
  }

  @Test
  public void exportRequiresProducerAndDetectsMethodConflicts() {
    Design d = design();
    d.points.get(1).principal = "trade-target";
    d.points.get(0).method = "io.example.Limit#old(java.lang.String)";
    d.points.get(1).method = "io.example.Limit#candidate(java.lang.String)";
    Detail a = publish(management.save("admin", save(d, 0)));
    rejected(422, () -> management.download("admin", export(a)));
    Export one = export(a);
    one.producer = "trade-target";
    JsonNode artifact = management.download("admin", one).reconcile;
    assertEquals(1, artifact.path("bindings").size());
    assertEquals("CANDIDATE", artifact.at("/bindings/0/side").asText());
    assertEquals(1, artifact.path("methods").size());
    Copy c = new Copy();
    c.appId = a.scene.appId;
    c.sceneId = a.scene.sceneId;
    c.expectedRevision = a.scene.revision;
    c.targetAppId = a.scene.appId;
    c.targetSceneId = "METHOD_COPY";
    c.targetPlanId = "method-copy";
    Detail b = publish(management.copy("admin", c));
    Export combined = export(a, b);
    combined.producer = "trade-source";
    rejected(409, () -> management.download("admin", combined));
  }

  @Test
  public void storageFailureRollsBackPlanAndHistory() {
    Detail first = management.save("admin", save(design(), 0));
    Change c = change(first);
    char[] text = new char[1025];
    Arrays.fill(text, 'x');
    c.note = new String(text);
    Design d = management.forPublish("admin", c);
    Preview p = preview(d);
    try {
      management.publish("admin", c, d, p);
      fail();
    } catch (IllegalArgumentException expected) {
    }
    assertNull(management.get("admin", change(first)).scene.publishedKey);
    assertEquals(1, management.get("admin", change(first)).scene.revision);
    db.read(
        connection -> {
          assertNull(
              new RelationalStore(db)
                  .plan(Json.digest(Arrays.asList(d.plan.appId, d.plan.sceneId, d.plan.planId))));
          return null;
        });
  }

  @Test
  public void httpManagementPermissionsPersistenceAndPublication() throws Exception {
    try (ServletWebServerApplicationContext context =
        (ServletWebServerApplicationContext)
            new SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.initialize-schema=true",
                    "--validation.server.schema=/schema.sql",
                    "--validation.server.db-user=sa",
                    "--validation.server.db-password=",
                    "--validation.server.jdbc-url=jdbc:h2:mem:http-managed-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=managed-admin-test-token",
                    "--validation.server.tokens.app=managed-app-test-token")) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      HttpJsonClient admin = new HttpJsonClient(base, "managed-admin-test-token", 20000);
      HttpJsonClient app = new HttpJsonClient(base, "managed-app-test-token", 2000);
      HttpURLConnection asset =
          (HttpURLConnection)
              new URL(base + "/studio/src/features/management/page.js").openConnection();
      assertEquals(200, asset.getResponseCode());
      asset.disconnect();
      for (String route :
          Arrays.asList(
              "list",
              "get",
              "save",
              "publish",
              "copy",
              "state",
              "history",
              "historical",
              "restore",
              "download",
              "plan")) {
        HttpURLConnection unauth =
            (HttpURLConnection) new URL(base + "/designer/scenes/" + route).openConnection();
        unauth.setRequestMethod("POST");
        assertEquals(401, unauth.getResponseCode());
        unauth.disconnect();
        rejected(
            403,
            () -> app.post("/designer/scenes/" + route, Collections.emptyMap(), JsonNode.class));
      }
      Detail draft = admin.post("/designer/scenes/save", save(design(), 0), Detail.class);
      assertEquals("DRAFT", draft.scene.status);
      assertEquals(1, admin.post("/designer/scenes/list", new Query(), Page.class).items.size());
      Design bad = Json.copy(draft.design, Design.class);
      bad.plan.checks.clear();
      Detail invalid =
          admin.post("/designer/scenes/save", save(bad, draft.scene.revision), Detail.class);
      rejected(422, () -> admin.post("/designer/scenes/publish", change(invalid), Detail.class));
      Detail valid =
          admin.post("/designer/scenes/save", save(design(), invalid.scene.revision), Detail.class);
      Detail published = admin.post("/designer/scenes/publish", change(valid), Detail.class);
      assertEquals("ACTIVE", published.scene.status);
      Artifact download =
          admin.post("/designer/scenes/download", export(published), Artifact.class);
      assertEquals(2, download.reconcile.path("bindings").size());
      assertEquals(
          4,
          admin
              .post("/designer/scenes/plan", export(published).scenes.get(0), ScenePlan.class)
              .checks
              .size());
      State pause = new State();
      pause.appId = published.scene.appId;
      pause.sceneId = published.scene.sceneId;
      pause.expectedRevision = published.scene.revision;
      pause.status = "PAUSED";
      admin.post("/designer/scenes/state", pause, Detail.class);
      assertEquals(
          0,
          admin
              .post("/designer/scenes/download", export(published), Artifact.class)
              .reconcile
              .at("/bindings/0/sampleRate")
              .asDouble(),
          0);
    }
  }

  @Test
  public void additiveMigrationPreservesExistingData() {
    db.initialize("/migration-config-management-h2.sql");
    Detail d = management.save("admin", save(design(), 0));
    db.initialize("/migration-config-management-h2.sql");
    assertEquals(Json.digest(d.design), Json.digest(management.get("admin", change(d)).design));
    Database mysql =
        Database.driver(
            "jdbc:h2:mem:mysql-managed-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            "sa",
            "");
    mysql.initialize("/schema-mysql.sql");
    mysql.initialize("/migration-config-management-mysql.sql");
  }
}
