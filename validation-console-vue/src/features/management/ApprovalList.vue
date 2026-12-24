<script setup lang="ts">
import { inject, ref } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import type { ApprovalRow } from "../../types";

/** 发布审批列表：查看冻结申请、处理审批和撤销申请。 */
const w = inject(WorkbenchKey)!;
const note = ref("");
const statusLabels: Record<string, string> = {
  PENDING: "待审批",
  APPROVED: "已通过",
  REJECTED: "已拒绝",
  CANCELLED: "已撤销",
  EXPIRED: "已过期",
};
function decide(row: ApprovalRow, action: "APPROVE" | "REJECT" | "CANCEL") {
  void w.decideApproval(row, action, note.value.trim());
}
</script>
<template>
  <section class="panel">
    <div class="section-heading">
      <h2>发布审批</h2>
      <button class="primary" @click="w.listApprovals()">查询审批单</button>
    </div>
    <p class="hint">
      申请提交时冻结设计和试算结果；审批通过只发布该快照。草稿继续变化会导致旧审批单无法发布。
    </p>
    <div class="grid three">
      <label class="field">应用<input v-model="w.approvalFilters.appId" /></label>
      <label class="field">场景<input v-model="w.approvalFilters.sceneId" /></label>
      <label class="field"
        >状态
        <select v-model="w.approvalFilters.status">
          <option value="">全部</option>
          <option v-for="(label, status) in statusLabels" :key="status" :value="status">
            {{ label }}
          </option>
        </select>
      </label>
    </div>
    <label class="field">审批说明<input v-model="note" placeholder="记录审批结论或撤销原因" /></label>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>应用 / 场景</th>
            <th>计划 / 申请序号</th>
            <th>状态</th>
            <th>申请人 / 审批人</th>
            <th>说明</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in w.approvals.value" :key="row.approvalKey">
            <td>
              <strong>{{ row.sceneId }}</strong><small>{{ row.appId }}</small>
            </td>
            <td>
              {{ row.planId }}<small>revision {{ row.expectedRevision }}</small>
            </td>
            <td><span class="badge" :class="row.status">{{ statusLabels[row.status] }}</span></td>
            <td>
              {{ row.applicant || "—" }}<small>{{ row.approver || "未处理" }}</small>
            </td>
            <td>
              {{ row.applicationNote || "—" }}<small>{{ row.decisionNote || "" }}</small>
            </td>
            <td>
              <div v-if="row.status === 'PENDING'" class="actions compact">
                <button class="primary" @click="decide(row, 'APPROVE')">批准发布</button>
                <button @click="decide(row, 'REJECT')">拒绝</button>
                <button @click="decide(row, 'CANCEL')">撤销</button>
              </div>
              <span v-else>{{ row.publishedAt ? "已发布" : "已结束" }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="!w.approvals.value.length" class="empty">暂无符合条件的发布审批单。</p>
    <div class="actions">
      <button @click="w.listApprovals()">首页</button>
      <button :disabled="!w.approvalNext.value" @click="w.listApprovals(w.approvalNext.value)">
        下一页
      </button>
    </div>
  </section>
</template>
