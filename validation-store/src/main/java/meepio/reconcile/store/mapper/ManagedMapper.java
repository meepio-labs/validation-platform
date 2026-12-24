package meepio.reconcile.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import meepio.reconcile.store.entity.ManagedRows.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 配置管理Mapper；BaseMapper写场景头，XML实现锁、游标列表及不可变快照。 */
public interface ManagedMapper extends BaseMapper<SceneRow> {
  /** 管理写操作锁定场景头，比较revision后再执行。 */
  SceneRow lockScene(@Param("key") String key);
  /** 低开销读取生命周期状态，不锁住同场景的所有采集请求。 */
  String sceneStatus(@Param("key") String key);
  /** 按应用、场景和状态筛选，使用摘要游标有界分页，不读取样例。 */
  List<SceneRow> listScenes(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("status") String status,
      @Param("after") String after,
      @Param("limit") int limit);
  /**
   * 按应用读取已发布场景。
   *
   * <p>该查询只保留 {@code published_key} 不为空的场景，专用于 SDK 运行期拉取配置。
   * 调用方传入“单次上限 + 1”的 limit，用于判断已发布场景是否超过单次返回上限，
   * 避免草稿或未发布场景占用查询窗口导致已发布场景被漏掉。
   */
  List<SceneRow> listPublishedScenes(
      @Param("appId") String appId, @Param("limit") int limit);
  /** 读取不可变设计头。 */
  DesignRow design(@Param("key") String key);
  /** 按顺序读取采集点。 */
  List<CaptureRow> captures(@Param("key") String key);
  /** 按顺序读取规则。 */
  List<RuleRow> rules(@Param("key") String key);
  /** 读取执行器字典。 */
  List<ExecutorRow> executors(@Param("key") String key);
  /** 有界倒序读取历史，不加载配置大字段。 */
  List<HistoryRow> history(
      @Param("key") String key, @Param("before") long before, @Param("limit") int limit);
  /** 精确读取历史操作用于还原或下载。 */
  HistoryRow historyEntry(@Param("key") String key, @Param("revision") long revision);
  /** 写入不可变配置快照，固定字段拍平，不覆盖已有快照。 */
  int insertDesign(DesignRow row);
  /** 写入不可变设计的采集绑定及样例，不覆盖已有快照。 */
  int insertCapture(CaptureRow row);
  /** 写入不可变设计的规则表达式，不覆盖已有快照。 */
  int insertRule(RuleRow row);
  /** 写入不可变设计的执行器配置，不覆盖已有快照。 */
  int insertExecutor(ExecutorRow row);
  /** 写入场景操作历史及对应快照，不覆盖已有快照。 */
  int insertHistory(HistoryRow row);
  /** 按审批单键加锁读取，审批决策和发布必须在同一事务内串行执行。 */
  ApprovalRow lockApproval(@Param("key") String key);
  /** 读取审批单详情，不持有行锁。 */
  ApprovalRow approval(@Param("key") String key);
  /** 有界读取审批单列表，使用审批单摘要键游标。 */
  List<ApprovalRow> listApprovals(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("status") String status,
      @Param("after") String after,
      @Param("limit") int limit);
  /** 查询场景当前待审批发布单，用于阻止同一场景重复申请。 */
  ApprovalRow pendingApproval(@Param("sceneKey") String sceneKey);
  /** 写入发布审批单。 */
  int insertApproval(ApprovalRow row);
  /** 更新审批状态、审批人与结论说明，不修改冻结快照。 */
  int updateApproval(ApprovalRow row);
  /** 审批发布成功后补写实际发布时间；只允许已批准单推进。 */
  int markApprovalPublished(@Param("key") String key, @Param("publishedAt") long publishedAt);
}
