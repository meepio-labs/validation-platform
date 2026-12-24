package meepio.reconcile.store.archive;

/** 冷存储段描述；只包含治理所需的稳定元数据，不携带任何业务采集正文。 */
public final class ArchiveSegment {
  /** 归档段对象键；文件实现为“租户摘要目录/UUID.jsonl”或“租户摘要目录/UUID.partial”。 */
  public final String key;
  /** 段文件当前字节数；仅用于容量观测和排序，不参与引用判定。 */
  public final long bytes;
  /** 段文件最后修改时间，Unix毫秒；治理用它判断是否超过保护宽限期。 */
  public final long lastModifiedAt;
  /** 是否为已封口段；false表示写入中断留下的partial片段。 */
  public final boolean sealed;

  /** 创建不可变段元数据，避免治理过程中字段被调用方意外修改。 */
  public ArchiveSegment(String key, long bytes, long lastModifiedAt, boolean sealed) {
    if (key == null || key.isEmpty() || bytes < 0 || lastModifiedAt < 0)
      throw new IllegalArgumentException("Invalid archive segment metadata");
    this.key = key;
    this.bytes = bytes;
    this.lastModifiedAt = lastModifiedAt;
    this.sealed = sealed;
  }
}
