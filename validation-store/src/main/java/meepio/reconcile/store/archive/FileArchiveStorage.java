package meepio.reconcile.store.archive;

import meepio.reconcile.api.support.Json;
import java.io.IOException;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/**
 * 文件归档实现：每轮批次一个段，刷盘后原子封口。
 *
 * <p>与SDK临时补传文件不同，正常写入和读取不会自动删除段；孤立段由生命周期治理服务确认数据库无引用后调用治理接口删除。
 */
public final class FileArchiveStorage implements ArchiveStorage, ArchiveSegmentGovernor {
  /** 归档根目录，生产必须使用持久共享存储并纳入备份，不得使用容器临时目录。 */
  private final Path root;
  /** 单实例回读上限，阻止损坏指针导致无限内存分配。 */
  private final int maxEntryBytes;
  /** 单段总字节上限。 */
  private final long maxBatchBytes;
  /** 固定部署参数；不在构造时创建目录，默认关闭归档也无文件副作用。 */
  public FileArchiveStorage(Path root, int maxEntryBytes, long maxBatchBytes) {
    if (maxEntryBytes < 1024 || maxBatchBytes < maxEntryBytes || maxBatchBytes > 1073741824L)
      throw new IllegalArgumentException("Invalid archive byte bounds");
    this.root = root.toAbsolutePath().normalize();
    this.maxEntryBytes = maxEntryBytes;
    this.maxBatchBytes = maxBatchBytes;
  }
  /** 将可信租户标识摘要为固定目录名，不接受请求指定路径。 */
  private String directory(String namespace) {
    if (namespace == null || namespace.isEmpty())
      throw new IllegalArgumentException("Namespace required");
    return Json.digest(namespace);
  }
  /** 校验输入总容量后按顺序写入，记录偏移；失败不返回任何可提交的指针。 */
  public List<ArchivePointer> writeBatch(String namespace, List<byte[]> entries) {
    if (entries.isEmpty() || entries.size() > 500)
      throw new IllegalArgumentException("Invalid archive batch");
    long total = 0;
    for (byte[] entry : entries) {
      if (entry.length < 1 || entry.length > maxEntryBytes)
        throw new IllegalArgumentException("Archive entry too large");
      total += entry.length + 1L;
    }
    if (total > maxBatchBytes) throw new IllegalArgumentException("Archive batch too large");
    String dir = directory(namespace);
    Path folder = root.resolve(dir);
    String id = UUID.randomUUID().toString();
    Path tmp = folder.resolve(id + ".partial"), sealed = folder.resolve(id + ".jsonl");
    List<ArchivePointer> result = new ArrayList<>();
    try {
      Files.createDirectories(folder);
      try (FileChannel out =
          FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        for (byte[] entry : entries) {
          ArchivePointer p = new ArchivePointer();
          p.key = dir + "/" + id + ".jsonl";
          p.offset = out.position();
          p.length = entry.length;
          p.digest = sha256(entry);
          ByteBuffer b = ByteBuffer.wrap(entry);
          while (b.hasRemaining()) out.write(b);
          out.write(ByteBuffer.wrap(new byte[] {10}));
          result.add(p);
        }
        out.force(true);
      }
      Files.move(tmp, sealed, StandardCopyOption.ATOMIC_MOVE);
      // 目录项同样刷盘；不支持这一持久化契约的文件系统应使用其它ArchiveStorage实现。
      for (Path path = folder; path != null; path = path.getParent()) {
        try (FileChannel directory = FileChannel.open(path, StandardOpenOption.READ)) {
          directory.force(true);
        }
      }
      return result;
    } catch (IOException e) {
      throw new IllegalStateException("Archive segment not durably sealed", e);
    }
  }
  /** 精确范围读取，拒绝路径穿越、跨租户引用、越界和摘要不匹配。 */
  public byte[] read(String namespace, ArchivePointer p) {
    String dir = directory(namespace);
    if (p == null
        || p.key == null
        || !p.key.matches(dir + "/[0-9a-f-]{36}\\.jsonl")
        || p.offset < 0
        || p.length < 1
        || p.length > maxEntryBytes) throw new IllegalStateException("Invalid archive pointer");
    Path file = root.resolve(p.key);
    try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ)) {
      if (p.offset > in.size() - p.length) throw new IOException("Truncated archive");
      ByteBuffer buffer = ByteBuffer.allocate(p.length);
      in.position(p.offset);
      while (buffer.hasRemaining())
        if (in.read(buffer) < 0) throw new IOException("Truncated archive");
      byte[] data = buffer.array();
      if (!sha256(data).equals(p.digest)) throw new IOException("Archive checksum mismatch");
      return data;
    } catch (IOException e) {
      throw new IllegalStateException("Archive unavailable or corrupt", e);
    }
  }
  /** 列出当前租户目录中超过保护时间的封口段和partial片段；只返回本实现创建的UUID命名文件。 */
  public List<ArchiveSegment> listSegments(String namespace, long modifiedBefore, int limit) {
    if (limit < 1 || limit > 10000)
      throw new IllegalArgumentException("Invalid archive segment limit");
    String dir = directory(namespace);
    Path folder = root.resolve(dir);
    if (!Files.isDirectory(folder)) return Collections.emptyList();
    List<ArchiveSegment> segments = new ArrayList<>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
      for (Path path : stream) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue;
        String name = path.getFileName().toString();
        boolean sealed = name.endsWith(".jsonl");
        if (!name.matches("[0-9a-f-]{36}\\.(jsonl|partial)")) continue;
        long modified = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
        if (modified >= modifiedBefore) continue;
        segments.add(
            new ArchiveSegment(
                dir + "/" + name,
                Files.size(path),
                modified,
                sealed));
      }
    } catch (IOException e) {
      throw new IllegalStateException("Archive segment listing failed", e);
    }
    segments.sort(
        (a, b) -> {
          int byTime = Long.compare(a.lastModifiedAt, b.lastModifiedAt);
          return byTime != 0 ? byTime : a.key.compareTo(b.key);
        });
    return segments.size() <= limit ? segments : new ArrayList<>(segments.subList(0, limit));
  }
  /** 删除未被引用且仍处于保护期之外的段；删除成功后同步目录项，避免重启后目录状态回退。 */
  public boolean deleteSegment(String namespace, ArchiveSegment segment, long modifiedBefore) {
    String dir = directory(namespace);
    if (segment == null
        || !segment.key.matches(dir + "/[0-9a-f-]{36}\\.(jsonl|partial)"))
      throw new IllegalStateException("Invalid archive segment");
    Path file = root.resolve(segment.key);
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
      long modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis();
      if (modified >= modifiedBefore || modified != segment.lastModifiedAt)
        return false;
      if (!Files.deleteIfExists(file)) return false;
      try (FileChannel directory = FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
        directory.force(true);
      }
      return true;
    } catch (IOException e) {
      throw new IllegalStateException("Archive segment deletion failed", e);
    }
  }
  /** 对实际写入字节做摘要，不依赖JSON字段排序。 */
  public static String sha256(byte[] data) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
      StringBuilder text = new StringBuilder();
      for (byte b : digest) text.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
      return text.toString();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
