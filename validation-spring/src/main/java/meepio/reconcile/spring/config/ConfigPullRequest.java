package meepio.reconcile.spring.config;

import java.util.ArrayList;
import java.util.List;

/** SDK 向平台拉取采集配置的请求对象； appId 和 producer 由服务端重新鉴权，不信任正文篡改身份。 */
public class ConfigPullRequest {
  /** 本次拉取的配置归属应用。 */
  public String appId;
  /** 可选场景过滤；为空时服务端返回该应用全部已发布场景。 */
  public List<String> sceneIds = new ArrayList<String>();
  /** 可选实际采集生产者；应用身份下必须等于认证主体。 */
  public String producer;
  /** SDK 当前配置摘要，便于诊断平台与运行端是否对齐。 */
  public String currentDigest;
}
