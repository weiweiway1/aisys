<script setup lang="ts">
import { computed } from "vue";
import { useProjects, useScope } from "./workspace";
import Tasks from "../tasks/index.vue";
import Leaderboard from "../leaderboard/index.vue";
import History from "./History.vue";

defineOptions({ name: "EvaluationWorkspace" });
const { route, router, scope, change } = useScope();
const { index, ready, reload, loading } = useProjects();
const execution = computed(() => route.path === "/evaluation/tasks");
const tabs = computed(() =>
  execution.value
    ? [
        { name: "tasks", label: "测试任务管理" },
        { name: "iterations", label: "测试迭代管理" },
        { name: "flow", label: "测试流程管理" }
      ]
    : [
        { name: "records", label: "测试记录管理" },
        { name: "scores", label: "测试结果管理" },
        { name: "reports", label: "测试报告" }
      ]
);
const tab = computed(
  () =>
    tabs.value.find(t => t.name === route.query.tab)?.name ||
    (execution.value ? "tasks" : "scores")
);
const selected = computed(() =>
  index.value.items.find(p => p.id === scope.value.projectId)
);
function select(value: number | string) {
  change(tab.value, {
    projectId: typeof value === "number" ? value : undefined,
    unassigned: value === "free" ? "true" : undefined,
    seriesId: undefined,
    rootId: undefined
  });
}
function switchPage() {
  router.push({
    path: execution.value ? "/evaluation/leaderboard" : "/evaluation/tasks",
    query: {
      ...route.query,
      previous: undefined,
      tab: execution.value ? "records" : "tasks",
      page: undefined,
      rootId: undefined
    }
  });
}
</script>
<template>
  <el-card v-loading="loading" shadow="never">
    <div class="workspace-head">
      <h2>{{ execution ? "测试执行" : "测试记录与结果" }}</h2>
      <el-select
        :model-value="scope.projectId || (scope.unassigned ? 'free' : 'all')"
        filterable
        style="width: 220px"
        @change="select"
      >
        <el-option label="全部可见项目" value="all" />
        <el-option label="未归属项目" value="free" />
        <el-option
          v-for="p in index.items"
          :key="p.id"
          :label="p.name"
          :value="p.id"
        />
      </el-select>
      <el-button v-if="execution" @click="router.push('/evaluation/projects')"
        >项目管理</el-button
      >
      <el-button @click="switchPage">{{
        execution ? "查看测试记录" : "返回测试执行"
      }}</el-button>
    </div>
    <el-tabs
      :model-value="tab"
      @tab-change="val => change(String(val), { rootId: undefined })"
    >
      <el-tab-pane
        v-for="t in tabs"
        :key="t.name"
        :name="t.name"
        :label="t.label"
      />
    </el-tabs>
    <div v-if="scope.rootId || scope.seriesId" class="workspace-head">
      <el-tag
        v-if="scope.rootId"
        closable
        @close="change(tab, { rootId: undefined })"
        >任务 #{{ scope.rootId }} 的执行记录</el-tag
      >
      <el-tag
        v-if="scope.seriesId"
        closable
        @close="change(tab, { seriesId: undefined })"
        >迭代组 #{{ scope.seriesId }}</el-tag
      >
    </div>
    <el-result
      v-if="!loading && !ready"
      icon="warning"
      title="无法获取测试项目"
    >
      <template #extra><el-button @click="reload">重试</el-button></template>
    </el-result>
    <template v-if="ready">
      <el-alert
        v-if="scope.projectId && !selected"
        title="项目不存在或无权访问，请切换项目"
        type="warning"
        :closable="false"
      />
      <template v-else>
        <Tasks
          v-if="tab === 'tasks'"
          :key="route.fullPath"
          :index="index"
          :scope="scope"
        />
        <Leaderboard
          v-else-if="tab === 'scores'"
          :key="route.fullPath"
          :scope="scope"
        />
        <History
          v-else
          :key="route.fullPath"
          :tab="tab"
          :scope="scope"
          :project="selected"
        />
      </template>
    </template>
  </el-card>
</template>
<style scoped>
.workspace-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 14px;
}
.workspace-head h2 {
  font-size: 18px;
  font-weight: 600;
  margin-right: auto;
}
.workspace-head .el-button + .el-button {
  margin-left: 0;
}
</style>
