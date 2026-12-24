package meepio.reconcile.spring.config;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/** 平台返回给 SDK 的已发布配置包；SDK 必须校验摘要后才能进入热更新。 */
public class ConfigPullResponse {
  /** 平台冻结并合并后的 reconcile.json 配置树。 */
  public JsonNode reconcile;
  /** 平台计算的配置摘要，SDK 重新解析后必须一致。 */
  public String configDigest;
  /** 本次配置包的最大场景版本号，用于诊断新旧程度。 */
  public long revision;
  /** 场景状态快照，不包含草稿和业务样例。 */
  public List<SceneSnapshot> scenes = new ArrayList<SceneSnapshot>();
  /** 人类可读提示，不作为程序状态判断依据。 */
  public String message;

  /** SDK 端需要的场景状态字段，与平台响应字段保持一致。 */
  public static class SceneSnapshot {
    /** 场景标识。 */
    public String sceneId;
    /** ACTIVE、PAUSED 或 OFFLINE。 */
    public String status;
    /** 场景配置版本号。 */
    public long revision;
  }
}
