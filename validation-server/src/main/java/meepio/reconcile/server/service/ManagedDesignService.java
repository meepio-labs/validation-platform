package meepio.reconcile.server.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import meepio.reconcile.api.exception.ProtocolException;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.designer.model.DesignModels.*;
import meepio.reconcile.server.approval.PublishApproval;
import meepio.reconcile.server.approval.PublishApprovalService;
import meepio.reconcile.server.config.ValidationServerProperties;
import meepio.reconcile.server.model.ManagedDesignModels.*;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.entity.ManagedRows.*;
import meepio.reconcile.store.mapper.ManagedMapper;
import meepio.reconcile.store.repository.RelationalStore;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import meepio.reconcile.web.security.RoleAuthorization;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 统一配置管理。草稿、发布产物、运行计划与操作历史通过关系存储隔离并原子更新。 */
@Service
public class ManagedDesignService {
  /** 平台事务入口；所有管理写操作在同一事务内完成。 */
  private final Database db;
  /** 计划发布复用线上校验逻辑；同一事务内调用，不嵌套独立事务。 */
  private final ValidationService validation;
  /** 场景摘要与快照Mapper。 */
  private final ManagedMapper mapper;
  /** 完整设计的关系映射器。 */
  private final ManagedDesignStore designs;
  /** 发布审批扩展点；所有发布最终仍必须通过该校验。 */
  private final PublishApprovalService approvals;
  /** 当前部署的发布审批模式，只有BUILTIN会生成内置审批单。 */
  private final ValidationServerProperties.ApprovalMode approvalMode;
  /** 平台生命周期集合。 */
  private static final Set<String> STATUSES =
      new HashSet<>(Arrays.asList("DRAFT", "ACTIVE", "PAUSED", "OFFLINE"));
  /** 内置发布审批允许的状态集合。 */
  private static final Set<String> APPROVAL_STATUSES =
      new HashSet<>(Arrays.asList("PENDING", "APPROVED", "REJECTED", "CANCELLED", "EXPIRED"));

  /** 注入平台存储、规则发布服务和审批扩展点；Spring装配使用该构造方法。 */
  @Autowired
  public ManagedDesignService(
      @Qualifier("platformDatabase") Database db,
      ValidationService validation,
      PublishApprovalService approvals,
      ValidationServerProperties properties) {
    this.db = db;
    this.validation = validation;
    this.mapper = db.mapper(ManagedMapper.class);
    this.designs = new ManagedDesignStore(mapper);
    this.approvals = approvals;
    this.approvalMode = properties.getApproval().getMode();
  }

  /** 兼容既有单测和普通Spring显式装配；默认按本地直接发布处理。 */
  public ManagedDesignService(Database db, ValidationService validation) {
    this(db, validation, new meepio.reconcile.server.approval.DirectPublishApprovalService(),
        new ValidationServerProperties());
  }
  /** 根据应用和场景计算主键，避免不同应用同名场景冲突。 */
  public static String sceneKey(String appId, String sceneId) {
    return Json.digest(Arrays.asList(appId, sceneId));
  }
  /** 查询仅返回轻量摘要，下一页用返回的游标继续。 */
  public Page list(String principal, Query q) {
    admin(principal);
    Json.require(q != null, "缺少查询条件");
    limit(q.limit);
    if (q.status != null && !q.status.isEmpty())
      Json.require(STATUSES.contains(q.status), "未知场景状态");
    ManagedDesignStore.length(q.appId, 128, "appId");
    ManagedDesignStore.length(q.sceneId, 128, "sceneId");
    ManagedDesignStore.length(q.after, 64, "after");
    return db.read(
        c -> {
          List<SceneRow> rows =
              mapper.listScenes(q.appId, q.sceneId, q.status, q.after, q.limit + 1);
          Page p = new Page();
          p.next = rows.size() > q.limit ? rows.get(q.limit - 1).sceneKey : null;
          p.items = new ArrayList<>(rows.subList(0, Math.min(q.limit, rows.size())));
          return p;
        });
  }
  /** 打开场景草稿。不会重新执行规则或修改已发布内容。 */
  public Detail get(String principal, Key key) {
    admin(principal);
    String id = key(key);
    return db.read(c -> detail(require(mapper.selectById(id))));
  }
  /** 保存草稿，已发布场景保留发布指针和当前接收状态。 */
  public Detail save(String principal, Save request) {
    admin(principal);
    Json.require(request != null, "缺少保存请求");
    String id = key(request);
    Design d = checkedDraft(request.design);
    Json.require(
        request.appId.equals(d.plan.appId) && request.sceneId.equals(d.plan.sceneId), "草稿与保存目标不一致");
    metadata(request);
    return db.tx(
        c -> {
          SceneRow row = mapper.lockScene(id);
          checkRevision(row, request.expectedRevision);
          boolean fresh = row == null;
          if (fresh) {
            row = new SceneRow();
            row.sceneKey = id;
            row.appId = request.appId;
            row.sceneId = request.sceneId;
            row.status = "DRAFT";
            row.createdAt = System.currentTimeMillis();
          }
          editable(row);
          row.title = request.title;
          row.owner = request.owner;
          row.description = request.description;
          draft(row, d, designs.save(d, null, System.currentTimeMillis()));
          finish(row, fresh, "SAVE", principal, request.note);
          return detail(row);
        });
  }
  /** 读取指定序号的已保存草稿供发布前试算；试算结束后仍会再次检查序号。 */
  public Design forPublish(String principal, Change request) {
    admin(principal);
    String id = key(request);
    return db.read(
        c -> {
          SceneRow row = require(mapper.selectById(id));
          checkRevision(row, request.expectedRevision);
          editable(row);
          return designs.read(row.draftKey);
        });
  }
  /** 工作台校验完成后，冻结产物、注册不可变运行计划、推进指针和记录历史，同事务提交。 */
  public Detail publish(String principal, Change request, Design checked, Preview preview) {
    admin(principal);
    requireDirectApprovalMode();
    String id = key(request);
    Json.require(preview != null && preview.valid, "试算未通过，不能发布");
    return db.tx(
        c -> {
          SceneRow row = require(mapper.lockScene(id));
          checkRevision(row, request.expectedRevision);
          editable(row);
          if (!Json.digest(designs.read(row.draftKey)).equals(Json.digest(checked)))
            throw new ProtocolException(409, "试算内容与已保存草稿不一致");
          publishInTransaction(principal, row, checked, preview, false, request.note, null);
          return detail(row);
        });
  }
  /** 兼容旧发布接口。首次可创建管理记录，已存在场景仅允许相同草稿，修改必须携带并发序号走管理接口。 */
  public Detail publishLegacy(String principal, Design incoming, Preview preview) {
    admin(principal);
    requireDirectApprovalMode();
    Design d = checkedDraft(incoming);
    String id = sceneKey(d.plan.appId, d.plan.sceneId);
    return db.tx(
        c -> {
          SceneRow row = mapper.lockScene(id);
          boolean fresh = row == null;
          if (fresh) {
            row = new SceneRow();
            row.sceneKey = id;
            row.appId = d.plan.appId;
            row.sceneId = d.plan.sceneId;
            row.title = d.plan.sceneId;
            row.owner = principal;
            row.description = "";
            row.status = "DRAFT";
            row.createdAt = System.currentTimeMillis();
          } else if (!Json.digest(designs.read(row.draftKey)).equals(Json.digest(d)))
            throw new ProtocolException(409, "该场景已纳入管理，请打开场景并使用并发序号保存及发布");
          editable(row);
          publishInTransaction(principal, row, d, preview, fresh, "兼容接口发布", null);
          return detail(row);
        });
  }
  /** 提交内置审批申请。申请事务内冻结设计和试算产物，后续草稿变化不影响已提交内容。 */
  public ApprovalRow submitApproval(
      String principal, ApprovalSubmit request, Design checked, Preview preview) {
    admin(principal);
    requireBuiltinApprovalMode();
    Json.require(preview != null && preview.valid, "试算未通过，不能提交发布审批");
    String id = key(request);
    String contentDigest = Json.digest(Arrays.asList(checked, preview.reconcile));
    return db.tx(
        c -> {
          SceneRow row = require(mapper.lockScene(id));
          checkRevision(row, request.expectedRevision);
          editable(row);
          if (!Json.digest(designs.read(row.draftKey)).equals(Json.digest(checked)))
            throw new ProtocolException(409, "试算内容与已保存草稿不一致");
          if (mapper.pendingApproval(id) != null)
            throw new ProtocolException(409, "该场景已有待审批发布，请先处理现有审批单");
          String designKey = designs.save(checked, preview.reconcile, System.currentTimeMillis());
          if (designKey.equals(row.publishedKey))
            throw new ProtocolException(409, "当前草稿与已发布配置一致，无需重复申请");
          ApprovalRow approval = new ApprovalRow();
          approval.approvalKey =
              meepio.reconcile.server.approval.ManagedDesignApprovalKeys.approvalKey(
                  row.appId, row.sceneId, row.revision, designKey);
          approval.sceneKey = row.sceneKey;
          approval.appId = row.appId;
          approval.sceneId = row.sceneId;
          approval.planId = preview.plan.planId;
          approval.expectedRevision = row.revision;
          approval.contentDigest = contentDigest;
          approval.designKey = designKey;
          approval.previewJson = Json.write(preview);
          approval.status = "PENDING";
          approval.applicant = principal;
          approval.applicationNote = request.note;
          approval.createdAt = System.currentTimeMillis();
          ManagedDesignStore.length(approval.applicationNote, 1024, "申请说明");
          mapper.insertApproval(approval);
          return approval;
        });
  }
  /** 有界查询发布审批单，审批单键游标保持稳定排序。 */
  public ApprovalPage listApprovals(String principal, ApprovalQuery query) {
    admin(principal);
    Json.require(query != null, "缺少审批查询条件");
    limit(query.limit);
    if (query.status != null && !query.status.isEmpty())
      Json.require(
          APPROVAL_STATUSES.contains(query.status), "未知审批状态：" + query.status);
    ManagedDesignStore.length(query.appId, 128, "appId");
    ManagedDesignStore.length(query.sceneId, 128, "sceneId");
    ManagedDesignStore.length(query.after, 64, "after");
    return db.read(
        c -> {
          List<ApprovalRow> rows =
              mapper.listApprovals(
                  query.appId, query.sceneId, query.status, query.after, query.limit + 1);
          ApprovalPage page = new ApprovalPage();
          page.next = rows.size() > query.limit ? rows.get(query.limit - 1).approvalKey : null;
          page.items = new ArrayList<>(rows.subList(0, Math.min(query.limit, rows.size())));
          return page;
        });
  }
  /** 审批决策。批准在同一事务内发布冻结快照；拒绝和撤销只推进审批状态。 */
  public Detail decideApproval(String principal, ApprovalDecision request) {
    admin(principal);
    Json.require(request != null, "缺少审批决策");
    Json.id(request.approvalKey);
    Json.require(
        "APPROVE".equals(request.action)
            || "REJECT".equals(request.action)
            || "CANCEL".equals(request.action),
        "未知审批动作：" + request.action);
    ManagedDesignStore.length(request.note, 1024, "审批说明");
    return db.tx(
        c -> {
          ApprovalRow approval = mapper.lockApproval(request.approvalKey);
          requireApproval(approval);
          if (!"PENDING".equals(approval.status))
            throw new ProtocolException(409, "审批单已处理：" + approval.status);
          if ("CANCEL".equals(request.action)) {
            if (!principal.equals(approval.applicant))
              throw new ProtocolException(403, "只有申请人可以撤销发布申请");
            approval.status = "CANCELLED";
            approval.approver = principal;
            approval.decisionNote = request.note;
            approval.decidedAt = System.currentTimeMillis();
            mapper.updateApproval(approval);
            return detail(require(mapper.selectById(approval.sceneKey)));
          }
          if (principal.equals(approval.applicant))
            throw new ProtocolException(403, "内置审批不允许申请人审批自己的发布申请");
          if ("REJECT".equals(request.action)) {
            approval.status = "REJECTED";
            approval.approver = principal;
            approval.decisionNote = request.note;
            approval.decidedAt = System.currentTimeMillis();
            mapper.updateApproval(approval);
            return detail(require(mapper.selectById(approval.sceneKey)));
          }
          SceneRow row = require(mapper.lockScene(approval.sceneKey));
          checkRevision(row, approval.expectedRevision);
          editable(row);
          Design design = designs.read(approval.designKey);
          if (!Json.digest(designs.read(row.draftKey)).equals(Json.digest(design)))
            throw new ProtocolException(409, "场景草稿与审批快照不一致，请撤销申请后重新提交");
          Preview preview = Json.read(approval.previewJson, Preview.class);
          if (!Json.digest(Arrays.asList(design, preview.reconcile))
              .equals(approval.contentDigest))
            throw new ProtocolException(409, "审批快照摘要校验失败");
          approval.status = "APPROVED";
          approval.approver = principal;
          approval.decisionNote = request.note;
          approval.decidedAt = System.currentTimeMillis();
          mapper.updateApproval(approval);
          publishInTransaction(principal, row, design, preview, false, request.note, approval);
          mapper.markApprovalPublished(approval.approvalKey, row.updatedAt);
          return detail(row);
        });
  }
  /** 唯一发布写入路径；暂停场景发布新配置仍保持暂停，避免编辑意外恢复流量。 */
  private void publishInTransaction(
      String principal,
      SceneRow row,
      Design d,
      Preview preview,
      boolean fresh,
      String note,
      ApprovalRow approval) {
    if (preview == null || !preview.valid) throw new ProtocolException(422, "试算未通过配置校验");
    PublishApproval request = new PublishApproval();
    request.principal = principal;
    request.appId = row.appId;
    request.sceneId = row.sceneId;
    request.planId = preview.plan.planId;
    request.contentDigest = Json.digest(Arrays.asList(d, preview.reconcile));
    request.expectedRevision = row.revision;
    if (approval != null) {
      request.approvalKey = approval.approvalKey;
      request.externalTicketId = approval.externalTicketId;
      // 批准和发布必须同事务提交；Database.read是独立只读事务，这里显式传递事务内状态。
      request.approvedInCurrentTransaction =
          "APPROVED".equals(approval.status)
              && approval.decidedAt > 0
              && approval.approver != null;
    }
    validation.registerSceneInTransaction(principal, preview.plan, request);
    String key = designs.save(d, preview.reconcile, System.currentTimeMillis());
    draft(row, d, key);
    row.publishedKey = key;
    row.publishedPlanId = preview.plan.planId;
    if ("DRAFT".equals(row.status)) row.status = "ACTIVE";
    finish(row, fresh, "PUBLISH", principal, note);
  }
  /** 内置审批模式下，直接发布接口必须改为提交审批申请，避免绕过审批单。 */
  private void requireDirectApprovalMode() {
    if (approvalMode == ValidationServerProperties.ApprovalMode.BUILTIN)
      throw new ProtocolException(409, "内置审批模式不能直接发布，请提交发布审批申请");
  }
  /** 内置审批申请入口只在BUILTIN模式可用，避免不同部署模式混用两套语义。 */
  private void requireBuiltinApprovalMode() {
    if (approvalMode != ValidationServerProperties.ApprovalMode.BUILTIN)
      throw new ProtocolException(409, "当前部署未启用内置发布审批");
  }
  /** 审批单缺失时返回404，不暴露其他场景是否存在。 */
  private void requireApproval(ApprovalRow row) {
    if (row == null) throw new ProtocolException(404, "审批单不存在");
  }
  /** 复制保存的草稿。新场景必须重新试算发布；采集点标识重建，避免合并配置时碰撞。 */
  public Detail copy(String principal, Copy request) {
    admin(principal);
    String source = key(request);
    Json.id(request.targetAppId);
    Json.id(request.targetSceneId);
    Json.id(request.targetPlanId);
    ManagedDesignStore.length(request.title, 256, "title");
    String target = sceneKey(request.targetAppId, request.targetSceneId);
    Json.require(!source.equals(target), "复制目标必须是新场景");
    return db.tx(
        c -> {
          SceneRow original = require(mapper.lockScene(source));
          checkRevision(original, request.expectedRevision);
          if (mapper.selectById(target) != null) throw new ProtocolException(409, "复制目标已存在");
          Design d = designs.read(original.draftKey);
          d.plan.appId = request.targetAppId;
          d.plan.sceneId = request.targetSceneId;
          d.plan.planId = request.targetPlanId;
          for (int i = 0; i < d.points.size(); i++) {
            Point p = d.points.get(i);
            p.binding.bindingId = "capture-" + target.substring(0, 20) + "-" + i;
            p.binding.appId = request.targetAppId;
            p.binding.sceneId = request.targetSceneId;
            p.binding.planId = request.targetPlanId;
          }
          SceneRow row = new SceneRow();
          row.sceneKey = target;
          row.appId = request.targetAppId;
          row.sceneId = request.targetSceneId;
          row.title = request.title;
          row.owner = original.owner;
          row.description = original.description;
          row.status = "DRAFT";
          row.createdAt = System.currentTimeMillis();
          draft(row, d, designs.save(d, null, System.currentTimeMillis()));
          finish(row, true, "COPY", principal, request.note);
          return detail(row);
        });
  }
  /** 暂停可恢复；下线保留历史且不可原地恢复，需要复用时复制到新场景。 */
  public Detail state(String principal, State request) {
    admin(principal);
    String id = key(request);
    return db.tx(
        c -> {
          SceneRow row = require(mapper.lockScene(id));
          checkRevision(row, request.expectedRevision);
          boolean pause = "ACTIVE".equals(row.status) && "PAUSED".equals(request.status);
          boolean resume = "PAUSED".equals(row.status) && "ACTIVE".equals(request.status);
          boolean offline = !"OFFLINE".equals(row.status) && "OFFLINE".equals(request.status);
          if (!pause && !resume && !offline)
            throw new ProtocolException(409, "状态不允许转换：" + row.status + " -> " + request.status);
          row.status = request.status;
          finish(
              row, false, pause ? "PAUSE" : resume ? "RESUME" : "OFFLINE", principal, request.note);
          return detail(row);
        });
  }
  /** 读取场景当前生命周期策略；返回值与场景列表保持同一结构。 */
  public SceneRow lifecycle(String principal, Key key) {
    admin(principal);
    String id = key(key);
    return db.read(c -> require(mapper.selectById(id)));
  }
  /** 保存场景级保留期并递增场景版本；只影响后续归档，不修改已归档数据。 */
  public SceneRow saveLifecycle(String principal, LifecycleSave request) {
    admin(principal);
    Json.require(request != null, "缺少生命周期策略");
    String id = key(request);
    checkRetention(request.successRetentionMs, "成功类保留期");
    checkRetention(request.resolvedRetentionMs, "异常类保留期");
    checkRetention(request.missingRetentionMs, "缺边类保留期");
    return db.tx(
        c -> {
          SceneRow row = require(mapper.lockScene(id));
          checkRevision(row, request.expectedRevision);
          row.successRetentionMs = request.successRetentionMs;
          row.resolvedRetentionMs = request.resolvedRetentionMs;
          row.missingRetentionMs = request.missingRetentionMs;
          finish(row, false, "LIFECYCLE", principal, request.note);
          return row;
        });
  }
  /** 按并发序号倒序查看操作历史，不加载大样例。 */
  public List<HistoryRow> history(String principal, History request) {
    admin(principal);
    String id = key(request);
    limit(request.limit);
    Json.require(request.before > 0, "历史游标必须大于0");
    return db.read(
        c -> {
          require(mapper.selectById(id));
          return mapper.history(id, request.before, request.limit);
        });
  }
  /** 查看历史草稿及当时冻结产物；明确标记仅供历史查阅，不代表当前可投产配置。 */
  public Map<String, Object> historical(String principal, Restore request) {
    admin(principal);
    String id = key(request);
    return db.read(
        c -> {
          HistoryRow h = historyEntry(id, request.historyRevision);
          DesignRow r = mapper.design(h.designKey);
          Map<String, Object> out = new LinkedHashMap<>();
          out.put("history", h);
          out.put("design", designs.read(h.designKey));
          out.put(
              "reconcile",
              r.reconcileJson == null ? null : Json.read(r.reconcileJson, JsonNode.class));
          out.put("message", "历史快照仅供查阅；当前可用采集配置请从场景列表下载。恢复历史只更改草稿。");
          return out;
        });
  }
  /** 从历史还原到草稿；不会改变发布指针和平台接收状态。 */
  public Detail restore(String principal, Restore request) {
    admin(principal);
    String id = key(request);
    return db.tx(
        c -> {
          SceneRow row = require(mapper.lockScene(id));
          checkRevision(row, request.expectedRevision);
          editable(row);
          HistoryRow h = historyEntry(id, request.historyRevision);
          Design d = designs.read(h.designKey);
          draft(row, d, h.designKey);
          finish(row, false, "RESTORE", principal, request.note);
          return detail(row);
        });
  }
  /** 合并已发布采集配置，按实际生产者过滤；共享投递参数、bindingId、方法映射冲突均拒绝。 */
  public Artifact download(String principal, Export request) {
    admin(principal);
    return mergedArtifact(request);
  }
  /**
   * SDK运行期配置拉取入口。
   *
   * <p>应用身份只能读取自己应用的配置，且不能指定其他生产者；平台角色沿用应用数据读取权限。
   * 该接口只返回已发布产物，不暴露草稿、样例和规则计划正文。
   */
  public SdkConfig sdkConfig(String principal, SdkConfigPull request) {
    Json.require(request != null && request.appId != null && !request.appId.isEmpty(), "缺少appId");
    Json.id(request.appId);
    if (!RoleAuthorization.canReadApplicationData(principal, request.appId))
      throw new ProtocolException(403, "应用身份只能读取自己的配置");
    String producer = request.producer == null || request.producer.isEmpty() ? principal : request.producer;
    Json.id(producer);
    BearerAuthenticationFilter.Role role =
        meepio.reconcile.web.security.AuthenticatedRoleContext.current();
    if (role == BearerAuthenticationFilter.Role.APPLICATION && !principal.equals(producer))
      throw new ProtocolException(403, "应用身份不能拉取其他生产者配置");
    List<Key> selected = new ArrayList<>();
    if (request.sceneIds == null || request.sceneIds.isEmpty()) {
      // 只查询已发布场景并取 51 条：第 51 条是超限标记，用于强制调用方分批指定场景。
      List<SceneRow> published = db.read(c -> mapper.listPublishedScenes(request.appId, 51));
      Json.require(!published.isEmpty(), "应用没有已发布场景");
      Json.require(published.size() <= 50, "已发布场景超过50个，请指定sceneIds分批拉取");
      for (SceneRow row : published) selected.add(newKey(row.appId, row.sceneId));
    } else {
      Json.require(request.sceneIds.size() <= 50, "每次最多拉取50个场景");
      Set<String> unique = new HashSet<>();
      for (String sceneId : request.sceneIds) {
        Json.id(sceneId);
        Json.require(unique.add(sceneId), "重复场景：" + sceneId);
        selected.add(newKey(request.appId, sceneId));
      }
    }
    Export export = new Export();
    export.scenes = selected;
    export.producer = producer;
    Artifact artifact = mergedArtifact(export);
    SdkConfig out = new SdkConfig();
    out.reconcile = artifact.reconcile;
    out.configDigest = Json.digest(artifact.reconcile);
    long revision = 0;
    for (SceneRow row : artifact.scenes) {
      revision = Math.max(revision, row.revision);
      SdkConfig.SceneSnapshot snapshot = new SdkConfig.SceneSnapshot();
      snapshot.sceneId = row.sceneId;
      snapshot.status = row.status;
      snapshot.revision = row.revision;
      out.scenes.add(snapshot);
    }
    out.revision = revision;
    return out;
  }
  /** 管理端下载与SDK拉取共用的合并逻辑；调用方必须先完成角色和数据级授权。 */
  private Artifact mergedArtifact(Export request) {
    Json.require(
        request != null
            && request.scenes != null
            && !request.scenes.isEmpty()
            && request.scenes.size() <= 50,
        "每次选择1至50个场景");
    if (request.producer != null && !request.producer.isEmpty()) Json.id(request.producer);
    return db.read(
        c -> {
          Artifact out = new Artifact();
          Set<String> selected = new HashSet<>(), producers = new TreeSet<>();
          String app = null;
          List<Design> ds = new ArrayList<>();
          List<JsonNode> artifacts = new ArrayList<>();
          for (Key k : request.scenes) {
            String id = key(k);
            Json.require(selected.add(id), "重复选择场景");
            SceneRow row = require(mapper.selectById(id));
            if (app == null) app = row.appId;
            Json.require(app.equals(row.appId), "合并下载必须选择同一归属应用的场景");
            if (row.publishedKey == null) throw new ProtocolException(409, row.sceneId + " 尚未发布");
            out.scenes.add(row);
            Design d = designs.read(row.publishedKey);
            ds.add(d);
            d.points.forEach(p -> producers.add(p.principal));
            artifacts.add(designs.artifact(row.publishedKey));
          }
          String producer = request.producer;
          if (producer == null || producer.isEmpty()) {
            if (producers.size() != 1)
              throw new ProtocolException(
                  422, "包含多个生产者，请指定producer：" + String.join(",", producers));
            producer = producers.iterator().next();
          }
          Json.require(producers.contains(producer), "所选场景没有该生产者的采集点");
          ObjectNode combined = null;
          Set<String> bindings = new HashSet<>();
          for (int i = 0; i < ds.size(); i++) {
            Design d = ds.get(i);
            Set<String> allowed = new HashSet<>();
            for (Point p : d.points)
              if (producer.equals(p.principal)) allowed.add(p.binding.bindingId);
            if (allowed.isEmpty())
              throw new ProtocolException(422, out.scenes.get(i).sceneId + " 没有所选生产者的采集点，请移除该场景");
            ObjectNode current = (ObjectNode) artifacts.get(i);
            ObjectNode opts = current.deepCopy();
            opts.remove(Arrays.asList("bindings", "methods", "scopes", "propagation"));
            if (combined == null) {
              combined = opts.deepCopy();
              combined.putArray("bindings");
              combined.putObject("methods");
              combined.putObject("scopes");
              combined.putObject("propagation").putObject("channels");
            }
            ObjectNode base = combined.deepCopy();
            base.remove(Arrays.asList("bindings", "methods", "scopes", "propagation"));
            if (!base.equals(opts)) throw new ProtocolException(409, "多个场景的投递或线程池配置不一致，请统一后下载");
            // 通道按稳定名称合并；同名配置必须相同，避免下载后改变另一场景的透传行为。
            Iterator<Map.Entry<String, JsonNode>> channels =
                current.path("propagation").path("channels").fields();
            while (channels.hasNext()) {
              Map.Entry<String, JsonNode> e = channels.next();
              merge(
                  (ObjectNode) combined.path("propagation").path("channels"),
                  e.getKey(),
                  e.getValue());
            }
            for (JsonNode binding : current.path("bindings")) {
              String id = binding.path("bindingId").asText();
              if (!allowed.contains(id)) continue;
              if (!bindings.add(id)) throw new ProtocolException(409, "采集点标识冲突：" + id);
              ObjectNode b = binding.deepCopy();
              if (!"ACTIVE".equals(out.scenes.get(i).status)) b.put("sampleRate", 0);
              ((ArrayNode) combined.get("bindings")).add(b);
            }
            Iterator<Map.Entry<String, JsonNode>> ms = current.path("methods").fields();
            while (ms.hasNext()) {
              Map.Entry<String, JsonNode> e = ms.next();
              if (allowed.contains(e.getValue().path("binding").asText()))
                merge((ObjectNode) combined.get("methods"), e.getKey(), e.getValue());
            }
            Iterator<Map.Entry<String, JsonNode>> ss = current.path("scopes").fields();
            while (ss.hasNext()) {
              Map.Entry<String, JsonNode> e = ss.next();
              merge((ObjectNode) combined.get("scopes"), e.getKey(), e.getValue());
            }
          }
          Iterator<String> scopeKeys = combined.path("scopes").fieldNames();
          while (scopeKeys.hasNext())
            if (combined.path("methods").has(scopeKeys.next()))
              throw new ProtocolException(409, "公共作用域方法与采集方法冲突");
          out.reconcile = combined;
          return out;
        });
  }
  /** 查看已发布平台规则，直接读取不可变运行计划。 */
  public meepio.reconcile.api.model.Models.ScenePlan publishedPlan(String principal, Key key) {
    admin(principal);
    String id = key(key);
    return db.read(
        c -> {
          SceneRow r = require(mapper.selectById(id));
          if (r.publishedKey == null) throw new ProtocolException(409, "场景尚未发布");
          return new RelationalStore(db)
              .plan(Json.digest(Arrays.asList(r.appId, r.sceneId, r.publishedPlanId)));
        });
  }
  /** 合并方法映射时拒绝不一致覆盖；同值作用域可共享。 */
  private void merge(ObjectNode target, String key, JsonNode value) {
    if (target.has(key) && !target.get(key).equals(value))
      throw new ProtocolException(409, "方法或作用域映射冲突：" + key);
    target.set(key, value);
  }
  /** 草稿只校验存储安全结构，允许缺少规则内容，发布时执行完整校验。 */
  private Design checkedDraft(Design source) {
    Json.require(
        source != null
            && Json.write(source).getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= 1024 * 1024,
        "设计草稿不能超过1MiB");
    Design d = Json.copy(source, Design.class);
    Json.require(d.plan != null, "缺少plan");
    Json.id(d.plan.appId);
    Json.id(d.plan.sceneId);
    Json.require(
        d.points != null
            && d.points.size() <= 16
            && d.plan.checks != null
            && d.plan.checks.size() <= 100
            && d.plan.executors != null
            && d.plan.executors.size() <= 100
            && d.fixtures != null
            && d.fixtures.size() <= 9,
        "草稿集合缺失或超过上限");
    Json.require(Double.isFinite(d.sampleRate), "采样比例必须是有限数值");
    for (Point p : d.points)
      Json.require(
          p != null && p.binding != null && Double.isFinite(p.binding.sampleRate), "采集点或采样值非法");
    for (Object s : d.plan.checks) Json.require(s != null, "规则不能为空");
    for (Map.Entry<String, meepio.reconcile.api.model.Models.ExecutorSpec> e :
        d.plan.executors.entrySet())
      Json.require(e.getKey() != null && e.getValue() != null, "执行器不能为空");
    return d;
  }
  /** 更新用于列表展示的草稿摘要。 */
  private void draft(SceneRow row, Design d, String key) {
    row.draftKey = key;
    row.validationType = d.plan.validationType == null ? null : d.plan.validationType.name();
    row.pointCount = d.points.size();
    row.sampleRate = d.sampleRate;
  }
  /** 写入并发序号及操作历史，实际操作者来自认证上下文。 */
  private void finish(SceneRow row, boolean fresh, String operation, String actor, String note) {
    ManagedDesignStore.length(note, 1024, "note");
    row.revision++;
    row.updatedAt = System.currentTimeMillis();
    if (fresh) mapper.insert(row);
    else mapper.updateById(row);
    HistoryRow h = new HistoryRow();
    h.sceneKey = row.sceneKey;
    h.revision = row.revision;
    h.operation = operation;
    h.status = row.status;
    h.designKey = row.draftKey;
    h.actor = actor;
    h.note = note;
    h.createdAt = row.updatedAt;
    mapper.insertHistory(h);
  }
  /** 将保存快照和发布快照按设计内容比较，忽略产物快照键的差异。 */
  private Detail detail(SceneRow row) {
    Detail d = new Detail();
    d.scene = row;
    d.design = designs.read(row.draftKey);
    d.unpublishedChanges =
        row.publishedKey == null
            || !Json.digest(d.design).equals(Json.digest(designs.read(row.publishedKey)));
    return d;
  }
  /** 校验并发序号，避免多个编辑页面无提示互相覆盖。 */
  private void checkRevision(SceneRow row, long expected) {
    if (expected < 0 || (row == null ? expected != 0 : row.revision != expected))
      throw new ProtocolException(409, "场景已被修改，请重新打开后再编辑；本次内容未覆盖平台配置");
  }
  /** 下线场景为只读归档，需复用时通过复制创建新场景。 */
  private void editable(SceneRow row) {
    if ("OFFLINE".equals(row.status)) throw new ProtocolException(409, "场景已下线，只能查看、下载或复制为新场景");
  }
  /** 定位历史条目，禁止跨场景读取。 */
  private HistoryRow historyEntry(String key, long revision) {
    HistoryRow row = mapper.historyEntry(key, revision);
    if (row == null) throw new ProtocolException(404, "历史记录不存在");
    return row;
  }
  /** 统一校验场景标识。 */
  private String key(Key key) {
    Json.require(key != null, "缺少场景");
    Json.id(key.appId);
    Json.id(key.sceneId);
    return sceneKey(key.appId, key.sceneId);
  }
  /** 构造并校验场景请求键，避免SDK入口直接拼接受信任对象。 */
  private Key newKey(String appId, String sceneId) {
    Key key = new Key();
    key.appId = appId;
    key.sceneId = sceneId;
    key(key);
    return key;
  }
  /** 缺失场景使用404，避免空对象被当成新场景修改。 */
  private SceneRow require(SceneRow row) {
    if (row == null) throw new ProtocolException(404, "场景不存在");
    return row;
  }
  /** 管理接口沿用管理员权限，负责人字段不作为授权信息。 */
  // TODO(COMPANY_PERMISSION): 入口可接AuthorizationProvider按员工、应用、场景、操作外部授权；列表查询仍需公司权限服务提供资源过滤语义。
  private void admin(String principal) {
    if (!RoleAuthorization.canManageConfiguration(principal))
      throw new ProtocolException(403, "需要租户管理员权限");
  }
  /** 列表和历史统一有界分页。 */
  private void limit(int limit) {
    Json.require(limit >= 1 && limit <= 100, "每页数量为1至100");
  }
  /** 检查可编辑描述长度，字段允许空字符串。 */
  private void metadata(Save request) {
    ManagedDesignStore.length(request.title, 256, "title");
    ManagedDesignStore.length(request.owner, 128, "owner");
    ManagedDesignStore.length(request.description, 2048, "description");
  }
  /** 保留期只能为空、0或正毫秒；空值代表继续使用部署配置。 */
  private void checkRetention(Long value, String name) {
    Json.require(value == null || value >= 0, name + "必须为空、0或正毫秒数");
  }
}
