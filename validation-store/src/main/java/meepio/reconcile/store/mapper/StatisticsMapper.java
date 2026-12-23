package meepio.reconcile.store.mapper;

import meepio.reconcile.api.model.StatisticsModels.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 小时级统计聚合专用SQL；所有重算查询都限定应用、场景和时间窗口。 */
public interface StatisticsMapper {
  /** 读取固定统计任务的增量游标和完成水位。 */
  JobState job(@Param("jobId") String jobId);
  /** 首次运行时创建任务状态；重复执行不会覆盖现有游标。 */
  int insertJob(@Param("jobId") String jobId, @Param("now") long now);
  /** 单个数据库内推进增量扫描游标；失败时整轮聚合回滚。 */
  int updateJob(
      @Param("jobId") String jobId,
      @Param("cursorAt") long cursorAt,
      @Param("cursorId") String cursorId,
      @Param("completedThrough") long completedThrough,
      @Param("now") long now);
  /** 按 updated_at/case_id 二元游标扫描实例轻量字段。 */
  List<UpdatedCaseRow> updatedCases(
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 重算指定应用、场景和小时桶的实例维度。 */
  List<CaseStatRow> caseRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt);
  /** 重算指定应用、场景和小时桶的异常规则维度。 */
  List<CheckStatRow> checkRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt);
  /** 重算指定应用、场景和小时桶的实例级覆盖输入。 */
  List<CoverageCaseRow> coverageCaseRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt);
  /** 重算指定应用、场景和小时桶的数据侧覆盖输入。 */
  List<CoverageSideRow> coverageSideRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt);
  /** 替换指定应用、场景和小时桶的实例聚合行。 */
  int deleteCaseRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("bucketAt") long bucketAt);
  /** 批量写入实例聚合行；调用方必须在同一事务内先删除旧桶。 */
  int insertCaseRows(@Param("rows") List<CaseStatRow> rows);
  /** 替换指定应用、场景和小时桶的规则聚合行。 */
  int deleteCheckRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("bucketAt") long bucketAt);
  /** 批量写入规则聚合行；调用方必须在同一事务内先删除旧桶。 */
  int insertCheckRows(@Param("rows") List<CheckStatRow> rows);
  /** 替换指定应用、场景和小时桶的覆盖聚合行。 */
  int deleteCoverageRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("bucketAt") long bucketAt);
  /** 批量写入覆盖聚合行；调用方必须在同一事务内先删除旧桶。 */
  int insertCoverageRows(@Param("rows") List<CoverageStatRow> rows);
  /** 查询统计任务完成水位；不存在时返回null。 */
  JobState findJob(@Param("jobId") String jobId);
  /** 按时间窗口查询实例聚合行；授权计划键由调用方传入。 */
  List<CaseStatRow> queryCaseRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt,
      @Param("planKeys") List<String> planKeys);
  /** 按时间窗口查询规则聚合行；授权计划键由调用方传入。 */
  List<CheckStatRow> queryCheckRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt,
      @Param("planKeys") List<String> planKeys);
  /** 按时间窗口查询覆盖聚合行。 */
  List<CoverageStatRow> queryCoverageRows(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt,
      @Param("planKeys") List<String> planKeys);
  /** 查询主体在应用和场景内可读取的计划键；管理员和归属应用由调用方直接放行。 */
  List<String> authorizedPlanKeys(
      @Param("principal") String principal,
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("fromAt") long fromAt,
      @Param("toAt") long toAt);
  /** 查询一个数据库内全部应用和场景的实例聚合，仅供运维总览使用。 */
  List<CaseStatRow> queryAllCaseRows(
      @Param("fromAt") long fromAt, @Param("toAt") long toAt);
}
