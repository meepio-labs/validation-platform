package meepio.reconcile.server.tenant;

/** 一个对账场景在本节点内的入口配额；配置在租户定义下，运行期不可动态创建。 */
public final class SceneQuotaDefinition {
  /** 本节点场景上报速率上限；0 表示沿用所属租户的 ingest-qps。 */
  private int ingestQps = 0;

  /** 读取本节点场景上报速率上限；0 表示沿用所属租户的 ingest-qps。 */
  public int getIngestQps() {
    return ingestQps;
  }

  /** 配置本节点场景上报速率上限；0 表示沿用所属租户的 ingest-qps。 */
  public void setIngestQps(int value) {
    ingestQps = value;
  }

  /** 本节点场景同时处理的上报请求上限；0 表示沿用所属租户的 max-concurrent。 */
  private int maxConcurrent = 0;

  /** 读取本节点场景同时处理的上报请求上限；0 表示沿用所属租户的 max-concurrent。 */
  public int getMaxConcurrent() {
    return maxConcurrent;
  }

  /** 配置本节点场景同时处理的上报请求上限；0 表示沿用所属租户的 max-concurrent。 */
  public void setMaxConcurrent(int value) {
    maxConcurrent = value;
  }
}
