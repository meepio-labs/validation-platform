package meepio.reconcile.server.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 结果查询与分析的进程内并发配置；只保护平台自身，不改变对账写入链路。 */
@ConfigurationProperties(prefix = "validation.server.observability")
public final class ObservabilityProperties {
  /** 在线精确分析并发数；复杂筛选会回退到该路径，默认保持保守容量。 */
  private int analysisConcurrency = 2;

  /** 读取小时聚合表的并发数；与在线分析隔离，避免看板请求挤占精确分析。 */
  private int statisticsConcurrency = 4;

  /** 读取在线精确分析并发数。 */
  public int getAnalysisConcurrency() {
    return analysisConcurrency;
  }

  /** 配置在线精确分析并发数，范围1~64。 */
  public void setAnalysisConcurrency(int value) {
    this.analysisConcurrency = value;
  }

  /** 读取小时聚合查询并发数。 */
  public int getStatisticsConcurrency() {
    return statisticsConcurrency;
  }

  /** 配置小时聚合查询并发数，范围1~64。 */
  public void setStatisticsConcurrency(int value) {
    this.statisticsConcurrency = value;
  }

  /** 启动前校验并发范围，防止配置成零或无界线程占用。 */
  void validate() {
    if (analysisConcurrency < 1
        || analysisConcurrency > 64
        || statisticsConcurrency < 1
        || statisticsConcurrency > 64)
      throw new IllegalArgumentException(
          "observability requires analysisConcurrency=1~64 and statisticsConcurrency=1~64");
  }
}
