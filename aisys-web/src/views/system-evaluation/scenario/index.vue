<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import dayjs from "dayjs";
import { getEvaluationTaskList, type EvaluationTask } from "@/api/evaluation";
import { canViewReport, statusOf } from "@/views/evaluation/taskStatus";
import ArrowRight from "~icons/ri/arrow-right-line";
import Chart from "~icons/ri/bar-chart-grouped-line";
import Cpu from "~icons/ri/cpu-line";
import FileText from "~icons/ri/file-text-line";
import FolderOpen from "~icons/ri/folder-open-line";
import ListSettings from "~icons/ri/list-settings-line";
import Refresh from "~icons/ri/refresh-line";

defineOptions({ name: "SystemEvaluationScenario" });

const flow = [
  {
    title: "配置任务",
    owner: "前端、网关与评测服务",
    description:
      "在测试任务中选择测评集和待测模型版本。请求经网关鉴权后，由评测服务创建任务，并为每个模型版本生成一个子任务。",
    output: "测试任务、测评集和待测模型版本",
    icon: ListSettings
  },
  {
    title: "准备输入",
    owner: "模型、数据集与存储服务",
    description:
      "测评集指定数据集版本和评测指标。评测服务解析模型镜像与样本文件的存储位置，将版本和指标配置传给执行端。",
    output: "模型镜像、样本文件和指标配置",
    icon: FolderOpen
  },
  {
    title: "调度执行",
    owner: "资源服务与计算节点 Agent",
    description:
      "点击启动后，评测服务通过消息队列下发子任务。资源服务分配计算节点，节点上的 Agent 下载所需文件，并启动 Docker 容器执行测试。",
    output: "子任务运行状态、日志和测量指标",
    icon: Cpu
  },
  {
    title: "回传结果",
    owner: "节点 Agent 与评测服务",
    description:
      "容器按约定输出测试结果。Agent 通过 WebSocket 回报，资源服务转发结果，评测服务保存指标并汇总子任务状态。",
    output: "模型测试结果、完成状态和失败信息",
    icon: Chart
  },
  {
    title: "查看报告",
    owner: "评测报告与前端",
    description:
      "报告服务根据测评集、模型版本和已保存的测试指标生成报告。可从测试记录打开报告，也可在测试结果管理中查看模型表现。",
    output: "测试结果报告和模型对比",
    icon: FileText
  }
];

const components = [
  {
    title: "接入与权限",
    description:
      "前端提供配置任务和查看结果的入口。网关转发接口请求，认证服务管理登录和菜单权限。"
  },
  {
    title: "模型与数据",
    description:
      "模型服务登记模型和版本，数据集服务管理样本与版本。训练服务可提供后续测试所需的模型检查点。"
  },
  {
    title: "任务与算力",
    description:
      "评测服务拆分任务并跟踪进度，资源服务调度可用节点，Agent 在节点上运行模型容器。"
  },
  {
    title: "结果与报告",
    description:
      "评测服务汇总测试指标与状态，报告服务依据已有结果生成分析报告，前端展示报告和排行榜。"
  },
  {
    title: "存储与通信",
    description:
      "对象存储保存样本和模型文件，PostgreSQL 记录业务数据，RabbitMQ 在服务间传递异步任务和状态。"
  },
  {
    title: "监控与通知",
    description:
      "配置管理提供节点和存储池视图，监控服务供管理员查询审计日志，通知服务管理消息和通知规则。"
  }
];

const activeStep = ref(0);
const currentStep = computed(() => flow[activeStep.value]);

const tasks = ref<EvaluationTask[]>([]);
const loading = ref(false);
const loadFailed = ref(false);

async function loadRecentTasks() {
  loading.value = true;
  loadFailed.value = false;
  try {
    const response = await getEvaluationTaskList({ page: 1, size: 4 });
    if (response.code === 0) {
      tasks.value = response.data?.items ?? [];
    } else {
      loadFailed.value = true;
    }
  } catch {
    loadFailed.value = true;
  } finally {
    loading.value = false;
  }
}

function formatDate(value?: string) {
  return value ? dayjs(value).format("YYYY-MM-DD HH:mm") : "—";
}

onMounted(loadRecentTasks);
</script>

<template>
  <main class="scenario">
    <header class="scenario-hero">
      <div class="scenario-hero__copy">
        <h1>智能系统测评</h1>
        <p>
          跟随一次测试，了解从选择模型和测评集，到调度运行、汇总指标和查看报告的完整过程。
        </p>
      </div>
      <router-link to="/evaluation/tasks" class="hero-action">
        进入测试任务 <ArrowRight aria-hidden="true" />
      </router-link>
    </header>

    <section class="flow-panel" aria-labelledby="scenario-flow">
      <header class="flow-panel__header">
        <h2 id="scenario-flow" class="section-heading">一次测试如何运行</h2>
        <p>选择阶段，查看负责的模块和该阶段的输出。</p>
      </header>
      <ol class="scenario-flow">
        <li v-for="(step, index) in flow" :key="step.title">
          <button
            type="button"
            class="flow-step"
            :aria-pressed="activeStep === index"
            aria-controls="flow-detail"
            @click="activeStep = index"
          >
            <span class="flow-step__icon">
              <component :is="step.icon" aria-hidden="true" />
            </span>
            <span>{{ step.title }}</span>
          </button>
        </li>
      </ol>
      <div id="flow-detail" class="flow-detail" aria-live="polite">
        <div class="flow-detail__principle">
          <p class="flow-detail__owner">{{ currentStep.owner }}</p>
          <h3>{{ currentStep.title }}</h3>
          <p>{{ currentStep.description }}</p>
        </div>
        <div class="flow-detail__result">
          <span>阶段输出</span>
          <p>{{ currentStep.output }}</p>
        </div>
      </div>
    </section>

    <section class="components-panel" aria-labelledby="system-components">
      <h2 id="system-components" class="section-heading">系统组成</h2>
      <dl class="component-list">
        <div v-for="item in components" :key="item.title">
          <dt>{{ item.title }}</dt>
          <dd>{{ item.description }}</dd>
        </div>
      </dl>
    </section>

    <section class="recent-panel" aria-labelledby="recent-tasks">
      <div class="recent-panel__header">
        <div>
          <h2 id="recent-tasks" class="section-heading">平台近期测试记录</h2>
          <p>按创建时间展示当前账号可查看的测评任务。</p>
        </div>
        <el-button :icon="Refresh" :loading="loading" @click="loadRecentTasks">
          刷新记录
        </el-button>
      </div>
      <el-skeleton v-if="loading && !tasks.length" :rows="2" animated />
      <p v-else-if="loadFailed" class="recent-panel__message" role="status">
        暂时无法读取测试记录，请刷新重试。
      </p>
      <div v-else-if="tasks.length" class="recent-panel__table">
        <el-table :data="tasks">
          <el-table-column prop="name" label="任务名称" min-width="180" />
          <el-table-column label="测评集" min-width="155">
            <template #default="{ row }">
              {{ row.benchmarkName || "—" }}
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100">
            <template #default="{ row }">
              <el-tag :type="statusOf(row.status).type" effect="light">
                {{ statusOf(row.status).label }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="160">
            <template #default="{ row }">
              {{ formatDate(row.createdAt) }}
            </template>
          </el-table-column>
          <el-table-column label="结果" width="96">
            <template #default="{ row }">
              <router-link
                v-if="row.id != null && canViewReport(row.status)"
                :to="{ name: 'EvaluationReport', params: { id: row.id } }"
                class="report-link"
              >
                查看报告
              </router-link>
              <span v-else>—</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
      <p v-else class="recent-panel__message" role="status">暂无测试记录</p>
    </section>
  </main>
</template>

<style scoped lang="scss">
.scenario {
  --panel-border: var(--el-border-color-lighter);

  display: grid;
  gap: 22px;
  max-width: 1480px;
  margin: 0 auto;
  padding: 16px clamp(12px, 2vw, 24px) 24px;
  color: var(--el-text-color-primary);
}

.scenario-hero {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: clamp(20px, 4vw, 40px);
  color: #ebf7ff;
  background: linear-gradient(115deg, #102542, #17375a 70%, #16435c);
  border: 1px solid #31536c;
  border-radius: 16px;

  &__copy {
    max-width: 650px;
  }

  h1 {
    margin: 0;
    font-size: clamp(1.8rem, 3vw, 2.55rem);
    font-weight: 700;
    line-height: 1.25;
  }

  p {
    margin: 10px 0 0;
    color: #cfdfec;
    font-size: 15px;
    line-height: 1.7;
  }
}

.hero-action {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  padding: 11px 16px;
  color: #102c40;
  font-weight: 650;
  background: #9de6e1;
  border-radius: 8px;

  &:hover {
    background: #c0f2ed;
  }
}

.flow-panel,
.components-panel {
  min-width: 0;
  padding: clamp(16px, 2vw, 24px);
  background: var(--el-bg-color);
  border: 1px solid var(--panel-border);
  border-radius: 14px;
}

.flow-panel__header {
  margin-bottom: 14px;

  p {
    margin: 4px 0 0;
    color: var(--el-text-color-secondary);
    font-size: 13px;
  }
}

.section-heading {
  margin: 0;
  font-size: 19px;
  font-weight: 650;
}

.scenario-flow {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  margin: 0 0 14px;
  padding: 0;
  list-style: none;
}

.flow-step {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  width: 100%;
  min-height: 60px;
  padding: 9px 5px;
  color: var(--el-text-color-primary);
  font-size: 14px;
  font-weight: 600;
  background: var(--el-fill-color-light);
  border: 1px solid var(--panel-border);
  border-radius: 9px;
  cursor: pointer;

  &__icon {
    display: inline-grid;
    flex: none;
    width: 28px;
    height: 28px;
    color: var(--el-color-primary);
    font-size: 18px;
    background: var(--el-bg-color);
    border-radius: 6px;
    place-items: center;
  }

  &:hover,
  &[aria-pressed="true"] {
    color: var(--el-color-primary);
    background: var(--el-color-primary-light-9);
    border-color: var(--el-color-primary-light-5);
  }
}

.flow-detail {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
  gap: 20px;
  padding: 16px 18px;
  background: var(--el-color-primary-light-9);
  border-radius: 10px;

  h3 {
    margin: 2px 0 7px;
    font-size: 17px;
    font-weight: 650;
  }

  p {
    margin: 0;
    color: var(--el-text-color-regular);
    line-height: 1.65;
  }

  &__owner,
  &__result span {
    color: var(--el-text-color-secondary);
    font-size: 12px;
  }

  &__result {
    padding-inline-start: 17px;
    border-inline-start: 1px solid var(--el-color-primary-light-7);

    p {
      margin-top: 5px;
      font-weight: 600;
    }
  }
}

.component-list {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin: 13px 0 0;

  > div {
    padding: 13px 14px;
    background: var(--el-fill-color-light);
    border: 1px solid var(--panel-border);
    border-radius: 8px;
  }

  dt {
    margin-bottom: 6px;
    font-weight: 650;
  }

  dd {
    margin: 0;
    color: var(--el-text-color-regular);
    font-size: 13px;
    line-height: 1.65;
  }
}

.recent-panel {
  min-width: 0;
  padding: 18px 22px;
  background: var(--el-bg-color);
  border: 1px solid var(--panel-border);
  border-radius: 14px;

  &__header {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    margin-bottom: 10px;

    p {
      margin: 4px 0 0;
      color: var(--el-text-color-secondary);
      font-size: 13px;
    }
  }

  &__message {
    padding: 14px 0 6px;
    color: var(--el-text-color-secondary);
  }
}

.report-link {
  color: var(--el-color-primary);
  font-weight: 500;

  &:hover {
    text-decoration: underline;
  }
}

@media (width <= 1050px) {
  .component-list {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (width <= 690px) {
  .scenario-flow {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .flow-detail,
  .component-list {
    grid-template-columns: 1fr;
  }

  .flow-detail__result {
    padding: 10px 0 0;
    border-block-start: 1px solid var(--el-color-primary-light-7);
    border-inline-start: 0;
  }
}

@media (width <= 420px) {
  .scenario-flow {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
