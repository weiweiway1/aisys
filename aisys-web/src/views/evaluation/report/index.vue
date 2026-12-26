<script setup lang="ts">
import { ref, onMounted, onUnmounted, computed, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage, ElButton, ElTag, ElSkeleton } from "element-plus";
import {
  getEvaluationReport,
  getEvaluationTaskResults,
  regenerateEvaluationReport
} from "@/api/evaluation";
import { getTask, type Task } from "@/api/evaluationWorkspace";
import ArrowLeft from "~icons/ep/arrow-left";
import Refresh from "~icons/ep/refresh";
import Download from "~icons/ep/download";
import Loading from "~icons/ep/loading";
import Document from "~icons/ri/file-text-line";
import { useRenderIcon } from "@/components/ReIcon/src/hooks";

defineOptions({ name: "EvaluationReport" });

const route = useRoute();
const router = useRouter();
const taskId = computed(() => Number(route.params.id));
const task = ref<Task>();
watch(taskId, async id => {
  task.value = undefined;
  if (!id) return;
  try {
    const row = await getTask(id);
    if (taskId.value === id) task.value = row;
  } catch (error) {
    ElMessage.error(error?.message || "无法获取执行信息");
  }
}, { immediate: true });

// ---- 状态 ----
const loading = ref(true);
const generating = ref(false);
const report = ref<any>(null); // 报告数据
const results = ref<any[]>([]); // 评测结果（用于展示指标概览）
const rawMd = ref(""); // Markdown 原文（用于渲染）
let loadVersion = 0;
let generationBaseline: number | null | undefined;
let disposed = false;
let pollTimer: ReturnType<typeof setTimeout> | null = null; // 轮询定时器

/** 状态映射 */
const statusConfig: Record<
  string,
  { type: string; label: string; color: string }
> = {
  pending: { type: "info", label: "等待生成", color: "#909399" },
  generating: { type: "warning", label: "正在生成中...", color: "#E6A23C" },
  completed: { type: "success", label: "已完成", color: "#67C23A" },
  failed: { type: "danger", label: "生成失败", color: "#F56C6C" }
};

const currentStatus = computed(() => report.value?.status ?? "pending");
const statusInfo = computed(
  () => statusConfig[currentStatus.value] || statusConfig.pending
);

// ---- 加载数据 ----
async function loadData() {
  if (!taskId.value) return;
  const version = loadVersion;
  loading.value = report.value == null;

  try {
    // 并行加载报告和评测结果
    const [reportRes, resultsRes] = await Promise.all([
      getEvaluationReport(taskId.value),
      getEvaluationTaskResults(taskId.value)
    ]);

    if (disposed || version !== loadVersion) return;
    if (reportRes?.code === 0 && reportRes.data) {
      // 后台尚未认领新请求时，旧失败/完成记录不能覆盖本次“正在生成”。
      const olderGeneration =
        reportRes.data.id === generationBaseline ||
        (generationBaseline != null &&
          reportRes.data.id != null &&
          reportRes.data.id < generationBaseline);
      if (
        generationBaseline !== undefined &&
        olderGeneration &&
        reportRes.data.status !== "generating"
      ) {
        return;
      }
      generationBaseline = undefined;
      report.value = reportRes.data;
      rawMd.value = reportRes.data.contentMd || "";
    }

    if (resultsRes?.code === 0 && resultsRes.data) {
      results.value = resultsRes.data;
    }
  } catch (e: any) {
    console.error("加载报告失败:", e);
  } finally {
    if (!disposed && version === loadVersion) {
      loading.value = false;
      clearPollTimer();
      if (currentStatus.value === "generating")
        pollTimer = setTimeout(loadData, 3000);
    }
  }
}

/** 清除轮询定时器 */
function clearPollTimer() {
  if (pollTimer != null) {
    clearTimeout(pollTimer);
    pollTimer = null;
  }
}

// ---- 重新生成 ----
async function handleRegenerate() {
  if (!taskId.value || generating.value || currentStatus.value === "generating")
    return;
  const version = ++loadVersion;
  generationBaseline = report.value?.id ?? null;
  clearPollTimer();
  generating.value = true;
  loading.value = false;
  report.value = { ...report.value, status: "generating", errorMessage: null };
  try {
    const res = await regenerateEvaluationReport(taskId.value, true);
    if (disposed || version !== loadVersion) return;
    if (res?.code !== 0) throw new Error(res?.message || "提交生成请求失败");
    ElMessage.success("已提交报告生成请求，完成后将自动显示");
    await loadData();
  } catch (e: any) {
    if (disposed || version !== loadVersion) return;
    generationBaseline = undefined;
    report.value = {
      ...report.value,
      status: "failed",
      errorMessage: `提交生成请求失败：${e?.message || "请稍后重试"}`
    };
    ElMessage.error(report.value.errorMessage);
  } finally {
    if (version === loadVersion) generating.value = false;
  }
}

// ---- 下载 ----
function handleDownloadMd() {
  window.open(
    `/api/v1/evaluation/tasks/${taskId.value}/report/download/md`,
    "_blank"
  );
}

function handleDownloadWord() {
  window.open(
    `/api/v1/evaluation/tasks/${taskId.value}/report/download/word`,
    "_blank"
  );
}

// ---- 返回列表 ----
function goBack() {
  const { from, ...query } = route.query;
  router.push({ path: from === "/evaluation/leaderboard" ? from : "/evaluation/tasks", query });
}

/** 格式化指标键名：top1_acc → Top-1 准确率 */
function metricFact(key: string, result?: any): any {
  if (!result) return undefined;
  try {
    return JSON.parse(report.value?.promptSummary || "{}").results
      ?.find((r: any) => r.modelVersionId === result.modelVersionId)?.metricFacts
      ?.find((m: any) => m.key === key);
  } catch { return undefined; }
}

function formatMetricKey(key: string, result?: any): string {
  const fact = metricFact(key, result);
  if (fact?.label) return fact.label;
  const map: Record<string, string> = {
    top1_acc: "Top-1 准确率",
    top5_acc: "Top-5 准确率",
    precision: "精确率",
    recall: "召回率",
    f1_score: "F1 值",
    mAP50: "mAP@50",
    mAP50_95: "mAP@50-95",
    speed_inference: "推理速度",
    speed_preprocess: "预处理速度",
    speed_postprocess: "后处理速度"
  };
  return map[key] || key.replace(/_/g, " ");
}

/** 已知比例显示百分比，其余保留数值，不推测单位。 */
function formatMetricValue(key: string, val: unknown, result?: any): string {
  const fact = metricFact(key, result);
  if (fact?.displayValue) return fact.displayValue;
  if (typeof val !== "number" || !Number.isFinite(val)) return String(val);
  if (
    [
      "top1_acc",
      "top5_acc",
      "accuracy",
      "precision",
      "recall",
      "f1_score",
      "mAP50"
    ].includes(key) &&
    val >= 0 &&
    val <= 1
  ) {
    return `${(val * 100).toFixed(2)}%`;
  }
  return Number(val.toPrecision(6)).toString();
}

/**
 * 转义 HTML 特殊字符（用于嵌入 HTML 的用户内容）。
 */
function escapeHtml(s: string): string {
  return s
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

/** 渲染报告实际使用的 Markdown 元素；表格必须有完整容器，正文先转义。 */
function renderMarkdown(md: string): string {
  const html: string[] = [];
  let table = false;
  let list = false;
  let code: string[] | null = null;
  const inline = (text: string) =>
    escapeHtml(
      text
        .replace(/\\([|\[\]*`])/g, "$1")
        .replace(/&lt;/g, "<")
        .replace(/&gt;/g, ">")
        .replace(/&amp;/g, "&")
    )
      .replace(/`([^`]+)`/g, "<code>$1</code>")
      .replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>");
  const closeTable = () => {
    if (table) {
      html.push("</tbody></table>");
      table = false;
    }
  };
  const closeList = () => {
    if (list) {
      html.push("</ul>");
      list = false;
    }
  };
  for (const line of (md || "").split(/\r?\n/)) {
    const text = line.trim();
    if (text.startsWith("```")) {
      if (code) {
        html.push(`<pre><code>${escapeHtml(code.join("\n"))}</code></pre>`);
        code = null;
      } else {
        closeTable();
        closeList();
        code = [];
      }
      continue;
    }
    if (code) {
      code.push(line);
      continue;
    }
    if (text.startsWith("|") && text.endsWith("|")) {
      closeList();
      const cells = text
        .slice(1, -1)
        .split(/(?<!\\)\|/)
        .map(c => c.trim());
      if (cells.every(c => /^:?-+:?$/.test(c))) continue;
      const tag = table ? "td" : "th";
      const row = `<tr>${cells.map(c => `<${tag}>${inline(c)}</${tag}>`).join("")}</tr>`;
      if (!table) {
        html.push(`<table><thead>${row}</thead><tbody>`);
        table = true;
      } else html.push(row);
      continue;
    }
    closeTable();
    if (/^- /.test(text)) {
      if (!list) {
        html.push("<ul>");
        list = true;
      }
      html.push(`<li>${inline(text.slice(2))}</li>`);
      continue;
    }
    closeList();
    if (!text) continue;
    const heading = /^(#{1,6}) (.+)$/.exec(text);
    if (heading)
      html.push(
        `<h${heading[1].length}>${inline(heading[2])}</h${heading[1].length}>`
      );
    else html.push(`<p>${inline(text)}</p>`);
  }
  closeTable();
  closeList();
  if (code) html.push(`<pre><code>${escapeHtml(code.join("\n"))}</code></pre>`);
  return html.join("\n");
}

function resultModelName(result: any): string {
  if (result.modelName) return result.modelName;
  try {
    const metadata = JSON.parse(
      report.value?.promptSummary || "{}"
    ).models?.find((m: any) => m.versionId === result.modelVersionId)?.metadata;
    if (metadata?.modelName)
      return [metadata.modelName, metadata.version].filter(Boolean).join(" ");
  } catch {
    /* 旧报告可能没有结构化上下文。 */
  }
  return `模型版本 ${result.modelVersionId}`;
}

watch(taskId, () => {
  ++loadVersion;
  generationBaseline = undefined;
  clearPollTimer();
  report.value = null;
  rawMd.value = "";
  generating.value = false;
  loadData();
});

onMounted(() => {
  loadData();
});

// 组件卸载时清除定时器，防止内存泄漏
onUnmounted(() => {
  disposed = true;
  ++loadVersion;
  clearPollTimer();
});
</script>

<template>
  <div class="report-page">
    <p v-if="task?.run" class="mb-3 text-sm text-(--el-text-color-secondary)">
      {{ task.run.projectName || "未归属项目" }} · {{ task.name }} · 第 {{ task.run.number }} 次执行
      <span v-if="task.run.previousTaskId"> · 上一任务 #{{ task.run.previousTaskId }} {{ task.run.previousTaskName }}</span>
    </p>
    <!-- 头部 -->
    <div class="header">
      <div class="header-left">
        <el-button :icon="useRenderIcon(ArrowLeft)" text @click="goBack"
          >返回列表</el-button
        >
        <h2 class="title">测试结果报告</h2>
        <ElTag v-if="report" :type="(statusInfo as any).type" effect="dark">
          {{ statusInfo.label }}
        </ElTag>
      </div>
      <div class="header-actions">
        <el-button
          v-if="task && !task.run?.readOnly && currentStatus !== 'generating'"
          :loading="generating"
          :icon="useRenderIcon(Refresh)"
          @click="handleRegenerate"
        >
          {{ currentStatus === "failed" ? "重新生成" : "重新生成" }}
        </el-button>
        <el-button
          v-if="currentStatus === 'completed' && rawMd"
          :icon="useRenderIcon(Document)"
          @click="handleDownloadMd"
        >
          下载 Markdown
        </el-button>
        <el-button
          v-if="currentStatus === 'completed' && rawMd"
          type="primary"
          :icon="useRenderIcon(Download)"
          @click="handleDownloadWord"
        >
          下载 Word
        </el-button>
      </div>
    </div>

    <!-- 骨架屏 -->
    <el-skeleton v-if="loading" :rows="12" animated />

    <div
      v-else-if="currentStatus === 'generating'"
      class="empty-state"
      role="status"
      aria-live="polite"
    >
      <el-icon class="is-loading" :size="36"><Loading /></el-icon>
      <h3>正在生成评测报告</h3>
      <p class="empty-desc">正在整理评测数据并生成分析，完成后将自动显示。</p>
    </div>

    <!-- 无报告提示 -->
    <div
      v-else-if="currentStatus === 'failed' || !report || !rawMd"
      class="empty-state"
    >
      <div class="empty-icon">📋</div>
      <h3>
        {{ currentStatus === "pending" ? "暂无评测报告" : "报告生成失败" }}
      </h3>
      <p v-if="task?.run?.readOnly" class="empty-desc">当前记录为只读，暂时没有可用报告。</p>
      <p v-else-if="currentStatus === 'pending'" class="empty-desc">
        评测完成后系统将自动生成分析报告。您也可以手动触发生成。
      </p>
      <p v-else-if="currentStatus === 'failed'" class="empty-desc error">
        {{ report?.errorMessage || "未知错误" }}
      </p>
      <el-button v-if="task && !task.run?.readOnly" type="primary" :loading="generating" @click="handleRegenerate">
        立即生成报告
      </el-button>
    </div>

    <!-- 报告内容（Markdown 渲染） -->
    <div v-else class="report-content">
      <!-- 指标概览卡片 -->
      <div v-if="results.length > 0" class="metrics-summary">
        <h4>📊 评测数据概览</h4>
        <div class="metric-cards">
          <div v-for="(result, idx) in results" :key="idx" class="metric-card">
            <span class="model-name">
              {{ resultModelName(result) }}
            </span>
            <div class="metrics-grid" v-if="result.overallScores">
              <div
                v-for="[key, val] of Object.entries(result.overallScores)
                  .filter(([, v]) => typeof v === 'number' && !Array.isArray(v))
                  .slice(0, 6)"
                :key="key"
                class="metric-item"
              >
                <span class="key">{{ formatMetricKey(key, result) }}</span>
                <span class="val">{{ formatMetricValue(key, val, result) }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- Markdown 正文 -->
      <div class="md-body" v-html="renderMarkdown(rawMd)"></div>

      <!-- 报告元信息 -->
      <div class="meta-info">
        <span v-if="report.llmModel">LLM 模型: {{ report.llmModel }}</span>
        <span v-if="report.generatedAt">
          生成时间: {{ new Date(report.generatedAt).toLocaleString() }}
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.report-page {
  padding: 20px;
  max-width: 1100px;
  margin: 0 auto;
}
.header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 24px;
  flex-wrap: wrap;
  gap: 12px;
}
.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}
.header-left .title {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
}
.header-actions {
  display: flex;
  gap: 8px;
}

/* 空状态 */
.empty-state {
  text-align: center;
  padding: 80px 20px;
}
.empty-icon {
  font-size: 64px;
  margin-bottom: 16px;
}
.empty-desc {
  color: #909399;
  margin-bottom: 20px;
  max-width: 400px;
  margin-left: auto;
  margin-right: auto;
}
.empty-desc.error {
  color: #f56c6c;
}

/* 指标概览 */
.metrics-summary {
  background: #f8f9fa;
  border-radius: 10px;
  padding: 18px 22px;
  margin-bottom: 24px;
}
.metrics-summary h4 {
  margin: 0 0 14px;
  font-size: 15px;
  font-weight: 600;
}
.metric-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 14px;
}
.metric-card {
  background: white;
  border-radius: 8px;
  padding: 14px 18px;
  box-shadow: 0 1px 4px rgba(0, 0, 0, 0.06);
}
.model-name {
  font-weight: 600;
  color: #303133;
  font-size: 14px;
  display: block;
  margin-bottom: 10px;
}
.metrics-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
}
.metric-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 6px 4px;
  border-radius: 6px;
  background: #fafbfc;
}
.metric-item .key {
  font-size: 11px;
  color: #909399;
  text-transform: uppercase;
}
.metric-item .val {
  font-size: 16px;
  font-weight: 700;
  color: #409eff;
}

/* Markdown 内容 */
.md-body {
  line-height: 1.8;
  color: #303133;
  font-size: 15px;
  word-wrap: break-word;
}
.md-body :deep(h1) {
  font-size: 26px;
  margin: 28px 0 16px;
  padding-bottom: 10px;
  border-bottom: 2px solid #e4e7ed;
}
.md-body :deep(h2) {
  font-size: 21px;
  margin: 24px 0 12px;
  color: #1a1a1a;
  border-left: 4px solid #409eff;
  padding-left: 12px;
}
.md-body :deep(h3) {
  font-size: 17px;
  margin: 20px 0 10px;
  color: #333;
}
.md-body :deep(p) {
  margin: 8px 0;
}
.md-body :deep(strong) {
  color: #1a1a1a;
}
.md-body :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 16px 0;
  font-size: 14px;
}
.md-body :deep(th),
.md-body :deep(td) {
  border: 1px solid #ebeef5;
  padding: 9px 12px;
  text-align: left;
}
.md-body :deep(th) {
  background: #f5f7fa;
  font-weight: 600;
  color: #606266;
}
.md-body :deep(tr:nth-child(even)) {
  background: #fafbfc;
}
.md-body :deep(code) {
  background: #f2f3f5;
  padding: 2px 6px;
  border-radius: 4px;
  font-family: "Fira Code", monospace;
  font-size: 13px;
  color: #e74c3c;
}
.md-body :deep(pre) {
  background: #1e1e1e;
  color: #d4d4d4;
  padding: 16px;
  border-radius: 8px;
  overflow-x: auto;
  margin: 16px 0;
}
.md-body :deep(pre code) {
  background: none;
  color: inherit;
  padding: 0;
}
.md-body :deep(hr) {
  border: none;
  border-top: 1px dashed #dcdfe6;
  margin: 24px 0;
}
.md-body :deep(blockquote) {
  border-left: 4px solid #409eff;
  margin: 12px 0;
  padding: 8px 16px;
  background: #ecf5ff;
  color: #606266;
}
.md-body :deep(ul),
.md-body :deep(ol) {
  padding-left: 24px;
  margin: 8px 0;
}
.md-body :deep(li) {
  margin: 4px 0;
}

/* 元信息 */
.meta-info {
  margin-top: 32px;
  padding-top: 16px;
  border-top: 1px solid #ebeef5;
  font-size: 13px;
  color: #909399;
  display: flex;
  gap: 24px;
  flex-wrap: wrap;
}
</style>

<style scoped>
.md-body :deep(table) {
  width: 100%;
  border-collapse: collapse;
  margin: 16px 0 24px;
  font-size: 14px;
}
.md-body :deep(th),
.md-body :deep(td) {
  border: 1px solid var(--el-border-color-lighter);
  padding: 10px 14px;
  text-align: left;
  vertical-align: top;
}
.md-body :deep(th) {
  background: var(--el-fill-color-light);
  font-weight: 600;
}
</style>
