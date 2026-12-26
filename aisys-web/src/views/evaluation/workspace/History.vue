<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  listRuns,
  stopTask,
  type Task,
  type Project,
  type Scope
} from "@/api/evaluationWorkspace";
import { getEvaluationTaskResults } from "@/api/evaluation";
import { canViewReport, statusOf } from "../taskStatus";
import { showError, stages, stamp, useScope } from "./workspace";
const props = defineProps<{ tab: string; scope: Scope; project?: Project }>();
const { route, router, change } = useScope();
const flow = props.tab === "flow";
const iterations = props.tab === "iterations";
const view =
  flow || iterations
    ? "tasks"
    : props.tab === "reports"
      ? "reports"
      : "records";
const rows = ref<Task[]>([]);
const total = ref(0);
const page = Number(route.query.page) || 1;
const selected = ref<Task>();
const loading = ref(false);
const detail = ref(false);
const scores = ref<Record<number, Record<string, number>>>({});
const steps = computed(() => {
  const labels = [];
  const p = props.project;
  if (p?.kind === "platform") labels.push("项目审核");
  labels.push("配置任务", "执行测试", "查看结果");
  if (p) labels.push("项目归档");
  return labels;
});
const active = computed(() => {
  const p = props.project;
  if (p?.stage === "archived") return steps.value.length;
  if (p && p.stage !== "active") return 0;
  const start = p?.kind === "platform" ? 1 : 0;
  if (!selected.value) return start;
  return start + (canViewReport(selected.value.status) ? 2 : 1);
});
async function load() {
  loading.value = true;
  try {
    const data = await listRuns(props.scope, view, page);
    rows.value = data.items;
    total.value = data.total;
    selected.value = rows.value[0];
  } catch (error) {
    showError(error);
  } finally {
    loading.value = false;
  }
}
onMounted(load);
async function inspect(row: Task) {
  selected.value = row;
  scores.value = {};
  detail.value = true;
  try {
    const res = await getEvaluationTaskResults(row.id);
    if (res.code !== 0) throw new Error(res.message);
    if (selected.value?.id !== row.id) return;
    for (const r of res.data ?? []) {
      scores.value[r.modelVersionId] = Object.fromEntries(
        Object.entries(r.overallScores ?? {}).filter(
          ([, v]) => typeof v === "number"
        )
      ) as Record<string, number>;
    }
  } catch (error) {
    showError(error);
  }
}
function report(row: Task) {
  router.push({
    path: "/evaluation/report/" + row.id,
    query: { ...route.query, from: route.path }
  });
}
function records(row: Task) {
  router.push({
    path: "/evaluation/leaderboard",
    query: {
      ...route.query,
      tab: "records",
      rootId: row.run.rootId,
      page: undefined
    }
  });
}
function iterate(row: Task) {
  router.push({
    path: "/evaluation/tasks",
    query: { tab: "tasks", projectId: row.projectId, previous: row.id }
  });
}
async function stop(row: Task) {
  try {
    await ElMessageBox.confirm("停止后可在任务管理中复测。", "停止本次执行？", {
      confirmButtonText: "停止",
      cancelButtonText: "取消"
    });
  } catch {
    return;
  }
  try {
    await stopTask(row.id);
    ElMessage.success("执行已停止");
    await load();
  } catch (error) {
    showError(error);
  }
}
</script>
<template>
  <div>
    <section v-if="flow" class="flow">
      <el-steps :active="active" finish-status="success" simple>
        <el-step v-for="step in steps" :key="step" :title="step" />
      </el-steps>
      <div class="bar">
        <span v-if="project"
          >{{ project.name }} · {{ project.owner }} ·
          {{ stages[project.stage] }}</span
        >
        <span v-if="selected"
          >{{ selected.name }} · {{ statusOf(selected.status).label }} ·
          {{
            stamp(
              selected.completedAt || selected.startedAt || selected.createdAt
            )
          }}</span
        >
        <el-button
          v-if="project && project.stage !== 'active'"
          type="primary"
          link
          @click="router.push('/evaluation/projects')"
          >查看项目</el-button
        >
        <el-button
          v-else-if="selected && canViewReport(selected.status)"
          type="primary"
          link
          @click="report(selected)"
          >查看报告</el-button
        >
        <el-button v-else link type="primary" @click="change('tasks')"
          >前往任务管理</el-button
        >
      </div>
    </section>
    <div class="bar">
      <span>{{
        iterations
          ? "新建任务时可关联上一任务。原配置重测会追加执行记录。"
          : flow
            ? "点击任务行查看当前步骤。"
            : "共 " + total + " 条执行记录"
      }}</span>
      <el-button size="small" @click="load">刷新</el-button>
    </div>
    <el-table
      v-loading="loading"
      :data="rows"
      :highlight-current-row="flow"
      row-key="id"
      empty-text="暂无符合条件的测试"
      @row-click="
        row => {
          if (flow) selected = row;
        }
      "
    >
      <el-table-column label="任务名称" min-width="180"
        ><template #default="{ row }">
          <el-button link type="primary" @click="inspect(row as Task)">{{
            row.name
          }}</el-button>
          <div class="hint">
            {{ row.run.projectName || "未归属项目" }} · #{{ row.id }}
          </div>
        </template></el-table-column
      >
      <el-table-column v-if="iterations" label="上一任务" min-width="165"
        ><template #default="{ row }">
          {{
            row.run.previousTaskId
              ? "#" + row.run.previousTaskId + " · " + row.run.previousTaskName
              : "初始任务"
          }}
        </template></el-table-column
      >
      <el-table-column
        label="评测基准"
        prop="benchmarkName"
        min-width="130"
        show-overflow-tooltip
      />
      <el-table-column label="执行次数" width="96"
        ><template #default="{ row }"
          >第 {{ row.run.number }} 次</template
        ></el-table-column
      >
      <el-table-column label="状态" width="110"
        ><template #default="{ row }">
          <el-tag :type="statusOf(row.status).type">{{
            statusOf(row.status).label
          }}</el-tag>
        </template></el-table-column
      >
      <el-table-column :label="iterations ? '创建时间' : '启动时间'" width="165"
        ><template #default="{ row }">{{
          stamp(iterations ? row.createdAt : row.startedAt)
        }}</template></el-table-column
      >
      <el-table-column label="操作" min-width="210" fixed="right"
        ><template #default="{ row }">
          <el-button
            v-if="iterations"
            link
            type="primary"
            @click="change('iterations', { seriesId: row.run.seriesId })"
            >查看关联</el-button
          >
          <el-button
            v-if="iterations && !row.run.readOnly"
            link
            type="primary"
            @click="iterate(row as Task)"
            >新建迭代</el-button
          >
          <el-button
            v-if="flow || iterations"
            link
            type="primary"
            @click="records(row as Task)"
            >记录</el-button
          >
          <el-button
            v-if="!iterations"
            link
            type="primary"
            @click="inspect(row as Task)"
            >详情</el-button
          >
          <el-button
            v-if="!iterations && canViewReport(row.status)"
            type="primary"
            link
            @click="report(row as Task)"
            >报告</el-button
          >
          <el-button
            v-if="flow && !row.run.readOnly && row.status === 'running'"
            type="danger"
            link
            @click="stop(row as Task)"
            >停止</el-button
          >
        </template></el-table-column
      >
    </el-table>
    <el-pagination
      v-if="total > 10"
      class="mt-4"
      layout="total,prev,pager,next"
      :current-page="page"
      :total="total"
      @current-change="v => change(tab, { page: v })"
    />
    <el-drawer
      v-model="detail"
      title="执行详情"
      size="min(560px,95vw)"
      append-to-body
    >
      <template v-if="selected">
        <h3>{{ selected.name }} · 第 {{ selected.run.number }} 次</h3>
        <p>
          {{ selected.run.projectName || "未归属项目" }} ·
          {{ selected.benchmarkName }}
        </p>
        <p v-if="selected.run.previousTaskId">
          上一任务 #{{ selected.run.previousTaskId }} ·
          {{ selected.run.previousTaskName }}
        </p>
        <p>
          启动于 {{ stamp(selected.startedAt) }}　结束于
          {{ stamp(selected.completedAt) }}
        </p>
        <p v-if="selected.run.datasetVersionIds">
          数据集版本 {{ selected.run.datasetVersionIds }}
        </p>
        <section v-for="s in selected.subtasks" :key="s.id" class="model">
          <b
            >模型版本 #{{ s.modelVersionId }} ·
            {{ statusOf(s.status).label }}</b
          >
          <p v-if="s.assignedNodeId">计算节点 #{{ s.assignedNodeId }}</p>
          <el-alert
            v-if="s.errorMessage"
            type="error"
            :closable="false"
            :title="s.errorMessage"
          />
          <div v-if="s.status === 'completed'" class="metrics">
            <span
              v-for="(value, metric) in scores[s.modelVersionId]"
              :key="metric"
              >{{ metric }} <strong>{{ value }}</strong></span
            >
          </div>
        </section>
        <el-button
          v-if="canViewReport(selected.status)"
          type="primary"
          @click="report(selected)"
          >查看测试报告</el-button
        >
      </template>
    </el-drawer>
  </div>
</template>
<style scoped>
.flow {
  padding: 14px;
  background: var(--el-fill-color-lighter);
  border-radius: 8px;
  margin-bottom: 18px;
}
.bar,
.metrics {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  color: var(--el-text-color-secondary);
  font-size: 14px;
}
.bar {
  justify-content: space-between;
  margin: 12px 0;
}
.hint,
p {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  margin: 5px 0;
}
h3 {
  font-size: 17px;
  font-weight: 600;
}
.model {
  margin: 16px 0;
  padding: 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  overflow-wrap: anywhere;
}
.metrics {
  margin-top: 10px;
}
strong {
  color: var(--el-text-color-primary);
}
</style>
