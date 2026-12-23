<script setup lang="ts">
import { computed } from "vue";
import type { Overview, Bucket } from "./types";
import { statusLabels, resolutionLabels, typeLabels, time } from "./labels";
/** 当前结果看板，所有数字均来自后端授权后的同一数据集合。 */
const props = defineProps<{ data: Overview; busy: boolean }>();
/** 状态分布支持下钻，时间桶仅显示当前结果的创建时间分布。 */
defineEmits<{ status: [value: string] }>();
/** 状态映射缺项表示零。 */
const count = (key: string) => props.data.statuses[key] || 0;
/** 趋势图纵轴使用实例总数。 */
const max = computed(() =>
  Math.max(1, ...props.data.buckets.map((b) => b.total)),
);
/** 生成 SVG 柱的高度，不使用内联 style，兼容控制台 CSP。 */
function height(value: number) {
  return (value / max.value) * 110;
}
/** 每个时间桶提供屏幕阅读器可读说明。 */
function bucketLabel(b: Bucket) {
  return `${time(b.fromAt)} 至 ${time(b.toAt)}：${b.total} 个实例，差异 ${b.statuses.DIFF || 0} 个`;
}
/** 覆盖率为 null 表示没有可用分母，不显示成 0%。 */
function percent(value: number | null) {
  return value === null ? "—" : (value * 100).toFixed(2) + "%";
}
</script>
<template>
  <section class="panel">
    <h2>结果概览</h2>
    <p class="hint">
      按实例创建时间筛选，展示当前最新状态。读取时间：{{
        time(data.generatedAt)
      }}；时区采用浏览器本地时区。
    </p>
    <p v-if="data.statisticsSource === 'AGGREGATE'" class="hint">
      当前使用小时级预聚合数据，统计窗口已扩展到整点；聚合已完成至
      {{ time(data.readyThrough + 1) }}
      <template v-if="!data.statisticsReady">
        ，本窗口尾部数据仍在补充，数字会随后台聚合更新
      </template>
      。
    </p>
    <div class="obs-kpis">
      <article>
        <span>实例总数</span><strong>{{ data.total }}</strong
        ><small>每个 caseId 只计一次</small>
      </article>
      <article>
        <span>已获得通过或差异结论</span><strong>{{ data.compared }}</strong
        ><small>MATCH + PASS + DIFF</small>
      </article>
      <article>
        <span>差异率</span
        ><strong>{{
          data.differenceRate === null
            ? "—"
            : (data.differenceRate * 100).toFixed(2) + "%"
        }}</strong
        ><small>DIFF / 已获结论实例</small>
      </article>
      <article>
        <span>待人工处理</span><strong>{{ data.resolutions.OPEN || 0 }}</strong
        ><small>可能包含迟到后已恢复的实例</small>
      </article>
      <article>
        <span>数据缺失</span><strong>{{ count("MISSING") }}</strong
        ><small>未作为比对一致统计</small>
      </article>
      <article>
        <span>执行异常 / 无法判定</span
        ><strong>{{ count("ERROR") + count("UNCOMPARABLE") }}</strong
        ><small>需要排查执行或证据</small>
      </article>
    </div>
    <p v-if="!data.total" class="notice">
      此范围暂无可见实例，差异率为“—”，不代表质量已经通过。
    </p>
    <h3>采集覆盖</h3>
    <p class="hint">
      覆盖率只统计显式 OPEN 声明的实例；未声明但已上报的数据单独展示，不用收到的数据冒充完整业务量。
    </p>
    <div class="obs-kpis">
      <article>
        <span>声明实例</span><strong>{{ data.coverage.declaredCases }}</strong
        ><small>存在 OPEN 事件</small>
      </article>
      <article>
        <span>已上报实例</span><strong>{{ data.coverage.reportedCases }}</strong
        ><small>至少一侧 RESULT</small>
      </article>
      <article>
        <span>声明后未上报</span
        ><strong>{{ data.coverage.declaredWithoutResult }}</strong
        ><small>没有任何结果事件</small>
      </article>
      <article>
        <span>未声明但已上报</span
        ><strong>{{ data.coverage.undeclaredWithResult }}</strong
        ><small>不进入覆盖率分母</small>
      </article>
      <article>
        <span>实例覆盖率</span
        ><strong>{{ percent(data.coverage.caseCoverageRate) }}</strong
        ><small>收到任一侧 / 声明实例</small>
      </article>
      <article>
        <span>数据侧覆盖率</span
        ><strong>{{ percent(data.coverage.coverageRate) }}</strong
        ><small>已到数据侧 / 应到数据侧</small>
      </article>
    </div>
    <details>
      <summary>查看数据侧覆盖明细</summary>
      <div class="obs-table-wrap">
        <table>
          <thead>
            <tr>
              <th>数据侧</th><th>应报样本</th><th>已报样本</th><th>未报样本</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(side, key) in data.coverage.sides" :key="key">
              <td>{{ key }}</td><td>{{ side.expected }}</td><td>{{ side.reported }}</td><td>{{ side.missing }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </details>
    <h3>当前结果分布 · 点击查看实例</h3>
    <div class="obs-distribution">
      <button
        v-for="(label, key) in statusLabels"
        :key="key"
        :disabled="busy"
        @click="$emit('status', String(key))"
      >
        <span>{{ label }}</span
        ><strong>{{ count(String(key)) }}</strong>
      </button>
    </div>
    <div class="grid two">
      <div>
        <h3>校验类型</h3>
        <p v-for="(n, key) in data.validationTypes" :key="key">
          {{ typeLabels[key] || key }}：{{ n }}
        </p>
      </div>
      <div>
        <h3>异常处理状态</h3>
        <p v-for="(label, key) in resolutionLabels" :key="key">
          {{ label }}：{{ data.resolutions[key] || 0 }}
        </p>
      </div>
    </div>
    <h3>按创建时间分段的当前结果</h3>
    <p class="hint">
      蓝柱为实例数，红柱为其中当前差异数。迟到数据会改变过去时间段的统计，这不是历史状态回放。
    </p>
    <svg
      viewBox="0 0 720 155"
      role="img"
      aria-label="创建时间分段的实例数及当前差异数"
      class="obs-chart"
    >
      <line x1="12" y1="124" x2="708" y2="124" stroke="#b9c8d9" />
      <g v-for="(b, i) in data.buckets" :key="b.fromAt">
        <title>{{ bucketLabel(b) }}</title>
        <rect
          :x="14 + i * 29"
          :y="124 - height(b.total)"
          width="20"
          :height="height(b.total)"
          fill="#4c78cf"
        />
        <rect
          :x="14 + i * 29"
          :y="124 - height(b.statuses.DIFF || 0)"
          width="20"
          :height="height(b.statuses.DIFF || 0)"
          fill="#c14d58"
        />
      </g>
      <text x="12" y="147" font-size="11" fill="#53677b">
        {{ time(data.fromAt) }}
      </text>
      <text x="708" y="147" text-anchor="end" font-size="11" fill="#53677b">
        {{ time(data.toAt) }}
      </text>
    </svg>
    <details>
      <summary>查看时间分段明细</summary>
      <div class="obs-table-wrap">
        <table>
          <thead>
            <tr>
              <th>时间段（左闭右开）</th>
              <th>实例数</th>
              <th>一致 / 通过</th>
              <th>差异</th>
              <th>等待</th>
              <th>缺数</th>
              <th>执行异常 / 无法判定</th>
              <th>仅观察</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="b in data.buckets" :key="b.fromAt">
              <td>{{ time(b.fromAt) }} — {{ time(b.toAt) }}</td>
              <td>{{ b.total }}</td>
              <td>{{ (b.statuses.PASS || 0) + (b.statuses.MATCH || 0) }}</td>
              <td>{{ b.statuses.DIFF || 0 }}</td>
              <td>{{ b.statuses.WAIT || 0 }}</td>
              <td>{{ b.statuses.MISSING || 0 }}</td>
              <td>
                {{ (b.statuses.ERROR || 0) + (b.statuses.UNCOMPARABLE || 0) }}
              </td>
              <td>{{ b.statuses.OBSERVED || 0 }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </details>
  </section>
</template>
