package meepio.reconcile.store.archive;

import java.util.List;

/**
 * 冷存储段治理扩展。
 *
 * <p>实现方必须继续遵守ArchiveStorage的租户边界：只能访问传入namespace对应的对象前缀或目录，
 * 不能把段键当成文件系统路径直接拼接。治理服务负责数据库引用判定，实现方负责列出和删除自身存储中的段。
 */
public interface ArchiveSegmentGovernor {
  /** 列出最后修改时间早于modifiedBefore的段；按最旧优先、键名稳定排序，最多返回limit个。 */
  List<ArchiveSegment> listSegments(String namespace, long modifiedBefore, int limit);
  /** 删除指定段；删除前必须重新校验租户、段键和实际修改时间仍早于modifiedBefore，成功返回true。 */
  boolean deleteSegment(
      String namespace, ArchiveSegment segment, long modifiedBefore);
}
