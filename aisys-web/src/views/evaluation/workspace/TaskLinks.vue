<script setup lang="ts">
import { ref, watch } from "vue";
import {
  listRuns,
  type ProjectIndex,
  type Task
} from "@/api/evaluationWorkspace";
import { showError } from "./workspace";

const props = defineProps<{ index: ProjectIndex }>();
const project = defineModel<number>("project");
const previous = defineModel<number>("previous");
const choices = ref<Task[]>([]);
const loading = ref(false);
const total = ref(0);
let page = 0;
let request = 0;
async function load(reset = false) {
  const id = ++request;
  if (reset) {
    choices.value = [];
    page = 0;
    total.value = 0;
  }
  if (!project.value && !props.index.direct) {
    loading.value = false;
    return;
  }
  loading.value = true;
  try {
    const res = await listRuns(
      project.value ? { projectId: project.value } : { unassigned: true },
      "tasks",
      page + 1,
      50
    );
    if (id !== request) return;
    choices.value.push(...res.items);
    total.value = res.total;
    page++;
  } catch (error) {
    showError(error);
  } finally {
    if (id === request) loading.value = false;
  }
}
watch(project, () => load(true), { immediate: true });
</script>
<template>
  <el-form-item label="所属项目" :required="!index.direct">
    <el-select
      v-model="project"
      :clearable="index.direct"
      filterable
      :placeholder="index.direct ? '不选项目，直接测试' : '请选择进行中的项目'"
      @change="previous = undefined"
    >
      <el-option
        v-for="p in index.items.filter(p => p.canExecute)"
        :key="p.id"
        :value="p.id"
        :label="p.name"
      />
    </el-select>
  </el-form-item>
  <el-form-item label="上一任务">
    <el-select
      v-model="previous"
      clearable
      filterable
      :disabled="!index.direct && !project"
      :loading="loading"
      placeholder="可选，关联后形成一次新迭代"
    >
      <el-option
        v-for="t in choices"
        :key="t.id"
        :value="t.id"
        :label="'#' + t.id + ' · ' + t.name"
      />
      <el-option
        v-if="previous && !choices.some(t => t.id === previous)"
        :value="previous"
        :label="'任务 #' + previous"
      />
      <template v-if="choices.length < total" #footer
        ><el-button link type="primary" @click="load()"
          >加载更多</el-button
        ></template
      >
    </el-select>
  </el-form-item>
</template>
