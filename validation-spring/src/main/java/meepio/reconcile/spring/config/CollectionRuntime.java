package meepio.reconcile.spring.config;

import com.fasterxml.jackson.databind.node.ObjectNode;
import meepio.reconcile.api.support.Json;
import meepio.reconcile.sdk.capture.Collector;
import meepio.reconcile.spring.aop.CaptureAdvisor;

/** 采集配置运行时网关；负责校验热更新边界并保持本地配置和运行对象一致。 */
public final class CollectionRuntime {
  /** 热更新处理结果，调用方可据此展示状态或提示重启。 */
  public enum ApplyResult {
    /** 新配置已完整生效。 */
    APPLIED,
    /** 配置摘要相同，无需替换运行对象。 */
    UNCHANGED,
    /** 修改了运行期不可安全替换的配置，需要重启进程。 */
    RESTART_REQUIRED
  }

  /** 启动时固定的不可热更新配置摘要，包含投递池、文件缓冲、快照边界和上下文通道。 */
  private final String startupRuntimeDigest;
  /** 当前生效配置的深拷贝；只保存启动时的对象直到一次热更新成功。 */
  private volatile CollectionOptions current;
  /** 接收新绑定并执行采集的 SDK 核心对象。 */
  private final Collector collector;
  /** 接收新的方法映射和公共入口映射。 */
  private final CaptureAdvisor advisor;

  /** 固定启动配置和运行对象；构造时立即校验，不允许半初始化运行时。 */
  public CollectionRuntime(CollectionOptions options, Collector collector, CaptureAdvisor advisor) {
    if (options == null || collector == null || advisor == null)
      throw new IllegalArgumentException("Runtime options and targets required");
    this.current = Json.copy(options, CollectionOptions.class);
    this.current.validate();
    this.collector = collector;
    this.advisor = advisor;
    this.startupRuntimeDigest = runtimeDigest(this.current);
  }

  /** 返回当前配置的深拷贝，防止调用方修改后影响正在运行的 SDK。 */
  public CollectionOptions current() {
    CollectionOptions value = current;
    return Json.copy(value, CollectionOptions.class);
  }

  /**
   * 应用新配置。
   *
   * <p>先校验完整配置，再比较运行期不可变部分；只有绑定、方法映射和作用域映射允许热更新。
   * 任一步失败都不改变旧配置，避免出现部分场景新、部分场景旧的混合状态。
   */
  public synchronized ApplyResult apply(CollectionOptions incoming) {
    if (incoming == null) throw new IllegalArgumentException("Incoming options required");
    CollectionOptions next = Json.copy(incoming, CollectionOptions.class);
    next.validate();
    String digest = Json.digest(next);
    if (digest.equals(Json.digest(current))) return ApplyResult.UNCHANGED;
    if (!runtimeDigest(next).equals(startupRuntimeDigest)) return ApplyResult.RESTART_REQUIRED;
    collector.update(next.bindings);
    advisor.update(next.methods, next.scopes);
    current = next;
    return ApplyResult.APPLIED;
  }

  /** 返回当前配置摘要，便于平台和 SDK 对齐同一次发布。 */
  public String digest() {
    return Json.digest(current);
  }

  /** 计算运行期不可替换字段摘要；热更新字段在比较前移除。 */
  private static String runtimeDigest(CollectionOptions options) {
    ObjectNode tree = (ObjectNode) Json.tree(options);
    tree.remove(java.util.Arrays.asList("bindings", "methods", "scopes"));
    return Json.digest(tree);
  }
}
