<script setup lang="ts">
import {
  onActivated,
  onBeforeUnmount,
  onDeactivated,
  onMounted,
  ref
} from "vue";
import { ElMessage } from "element-plus";
import {
  exportOnnx,
  getOnnxDownload,
  getOnnxStatus,
  type OnnxStatus
} from "@/api/model";

const props = defineProps<{
  modelId: string;
  versionId: string | number;
}>();
const state = ref<OnnxStatus>();
const busy = ref(false);
const downloading = ref(false);
const statusError = ref(false);
let timer: ReturnType<typeof setTimeout>;
let active = false;

async function update(start = false) {
  if (busy.value) return;
  clearTimeout(timer);
  busy.value = true;
  try {
    const response = start
      ? await exportOnnx(
          props.modelId,
          props.versionId,
          !!state.value?.downloadable
        )
      : await getOnnxStatus(props.modelId, props.versionId);
    if (response.code !== 0 || !response.data)
      throw new Error(response.message || "读取导出状态失败");
    state.value = response.data;
    statusError.value = false;
    if (active && state.value.status === "running")
      timer = setTimeout(() => update(), 3000);
  } catch (error) {
    statusError.value = true;
    if (start)
      ElMessage.error(error instanceof Error ? error.message : "导出请求失败");
  } finally {
    busy.value = false;
  }
}

async function download() {
  downloading.value = true;
  try {
    const response = await getOnnxDownload(props.modelId, props.versionId);
    if (response.code !== 0 || !response.data)
      throw new Error(response.message || "获取下载链接失败");
    const url = new URL(response.data.url);
    if (!["http:", "https:"].includes(url.protocol))
      throw new Error("下载链接无效");
    const link = document.createElement("a");
    link.href =
      url.hostname === "seaweedfs" || url.port === "8333"
        ? `/s3-upload${url.pathname}${url.search}`
        : url.href;
    link.download = response.data.fileName;
    link.rel = "noreferrer";
    link.click();
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : "下载失败");
    void update();
  } finally {
    downloading.value = false;
  }
}

function activate() {
  if (active) return;
  active = true;
  void update();
}

function stop() {
  active = false;
  clearTimeout(timer);
}

onMounted(activate);
onActivated(activate);
onDeactivated(stop);
onBeforeUnmount(stop);
</script>

<template>
  <div v-if="statusError">
    <el-button link type="primary" :loading="busy" @click="update()">
      重新查询导出状态
    </el-button>
  </div>
  <span v-else-if="!state">查询中…</span>
  <el-button v-else-if="state.status === 'running'" link loading>
    正在导出
  </el-button>
  <div v-else>
    <el-button
      v-if="state.downloadable"
      type="primary"
      link
      :loading="downloading"
      @click="download"
    >
      下载 ONNX
    </el-button>
    <el-button
      :type="state.downloadable ? 'default' : 'primary'"
      link
      :loading="busy"
      @click="update(true)"
    >
      {{
        state.downloadable
          ? "重新导出"
          : state.status === "failed"
            ? "重试导出"
            : "导出 ONNX"
      }}
    </el-button>
    <div v-if="state.status === 'failed'" class="export-error">
      {{ state.message || "导出失败"
      }}{{ state.downloadable ? "，仍可下载上次导出文件" : "" }}
    </div>
  </div>
</template>

<style scoped>
.export-error {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--el-color-danger);
  overflow-wrap: anywhere;
}
</style>
