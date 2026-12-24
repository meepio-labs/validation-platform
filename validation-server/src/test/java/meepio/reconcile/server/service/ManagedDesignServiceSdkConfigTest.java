package meepio.reconcile.server.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.util.UUID;
import meepio.reconcile.server.model.ManagedDesignModels.SdkConfigPull;
import meepio.reconcile.store.Database;
import meepio.reconcile.store.entity.ManagedRows.SceneRow;
import meepio.reconcile.store.mapper.ManagedMapper;
import meepio.reconcile.web.security.AuthenticatedRoleContext;
import meepio.reconcile.web.security.BearerAuthenticationFilter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** 验证SDK配置拉取只基于已发布场景做选择，草稿不能占用场景上限窗口。 */
public final class ManagedDesignServiceSdkConfigTest {
  /** 测试应用身份，服务层必须允许其读取自身配置。 */
  private static final String APP_ID = "sdk-app";

  /** 建立内存库并初始化完整表结构，避免测试依赖外部MySQL。 */
  @Before
  public void setUp() {
    AuthenticatedRoleContext.set(BearerAuthenticationFilter.Role.APPLICATION);
  }

  /** 清理过滤器写入的ThreadLocal角色，防止测试线程复用时发生角色串扰。 */
  @After
  public void tearDown() {
    AuthenticatedRoleContext.clear();
  }

  /**
   * 未指定场景时，服务端必须查询已发布场景而不是普通场景列表。
   *
   * <p>先写入60个未发布场景占住按scene_key排序的前51行，再写入51个已发布场景。
   * 旧实现会误判“应用没有已发布场景”；正确行为是识别已发布场景超过50个，
   * 并要求调用方显式指定sceneIds分批拉取。
   */
  @Test
  public void sdkConfigUsesPublishedScenesWhenDraftsFillTheSceneWindow() {
    Database db =
        Database.driver(
            "jdbc:h2:mem:managed-sdk-config-" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
            "sa",
            "");
    db.initialize("/schema.sql");
    ManagedMapper mapper = db.mapper(ManagedMapper.class);
    db.tx(
        c -> {
          for (int i = 0; i < 60; i++) mapper.insert(scene("draft", i, false));
          for (int i = 0; i < 51; i++) mapper.insert(scene("published", i, true));
          return null;
        });
    ManagedDesignService service = new ManagedDesignService(db, new ValidationService(db));
    SdkConfigPull request = new SdkConfigPull();
    request.appId = APP_ID;
    try {
      service.sdkConfig(APP_ID, request);
      fail("已发布场景超过单次拉取上限时必须拒绝");
    } catch (IllegalArgumentException e) {
      assertEquals("已发布场景超过50个，请指定sceneIds分批拉取", e.getMessage());
    }
  }

  /** 构造最小场景头；测试重点是指针选择，不加载快照正文。 */
  private SceneRow scene(String prefix, int ordinal, boolean published) {
    SceneRow row = new SceneRow();
    row.sceneKey = prefix + "-" + String.format("%03d", ordinal);
    row.appId = APP_ID;
    row.sceneId = prefix + "_" + String.format("%03d", ordinal);
    row.title = "SDK配置拉取测试场景";
    row.owner = "sdk-owner";
    row.description = "验证已发布场景选择边界";
    row.status = published ? "ACTIVE" : "DRAFT";
    row.revision = 1;
    row.publishedKey = published ? "published-key-" + String.format("%03d", ordinal) : null;
    row.publishedPlanId = published ? "published-plan" : null;
    row.validationType = "DUAL_COMPARE";
    row.pointCount = 0;
    row.sampleRate = 1.0D;
    row.createdAt = 1L;
    row.updatedAt = 1L;
    return row;
  }
}
