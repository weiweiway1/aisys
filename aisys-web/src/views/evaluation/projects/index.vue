<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  editProject,
  getProject,
  type Project,
  type ProjectDetails
} from "@/api/evaluationWorkspace";
import {
  actions,
  showError,
  stages,
  stamp,
  useProjects,
  useScope
} from "../workspace/workspace";

defineOptions({ name: "EvaluationProjects" });
const { index, loading, reload } = useProjects();
const { route, router, change } = useScope();
const tab = computed(() => String(route.query.tab || "platform"));
const keyword = ref("");
const filtered = computed(() =>
  index.value.items
    .filter(
      p =>
        (tab.value === "review"
          ? p.kind === "platform" &&
            ["submitted", "returned", "active", "archived"].includes(p.stage)
          : p.kind === tab.value) &&
        [p.name, p.owner, p.description].some(v =>
          v?.includes(keyword.value.trim())
        )
    )
    .sort((a, b) => Number(b.canReview) - Number(a.canReview))
);
const pending = computed(
  () => index.value.items.filter(p => p.canReview).length
);
const dialog = ref(false);
const editing = ref<number>();
const form = reactive({
  name: "",
  description: "",
  kind: "platform" as Project["kind"]
});
const details = ref<ProjectDetails>();
const drawer = ref(false);
const username = ref("");
const busy = ref(false);

function open(row?: Project) {
  editing.value = row?.id;
  form.name = row?.name ?? "";
  form.description = row?.description ?? "";
  form.kind = row?.kind ?? (tab.value === "self" ? "self" : "platform");
  dialog.value = true;
}
async function inspect(id: number) {
  try {
    details.value = await getProject(id);
    username.value = "";
    drawer.value = true;
  } catch (error) {
    showError(error);
  }
}
async function save(request: () => Promise<void>, message: string) {
  if (busy.value) return;
  busy.value = true;
  try {
    await request();
    ElMessage.success(message);
    dialog.value = false;
    await reload();
    if (drawer.value && details.value) await inspect(details.value.project.id);
  } catch (error) {
    showError(error);
  } finally {
    busy.value = false;
  }
}
function submit() {
  if (!form.name.trim()) return ElMessage.warning("请填写项目名称");
  const id = editing.value;
  save(
    () =>
      editProject(
        id ? "/" + id : "",
        { ...form, name: form.name.trim() },
        id ? "put" : "post"
      ),
    id ? "项目已更新" : "项目已创建"
  );
}
async function decide(row: Project, action: string) {
  let comment = "";
  try {
    if (["approve", "return"].includes(action)) {
      const result = await ElMessageBox.prompt(row.name, actions[action], {
        confirmButtonText: actions[action],
        cancelButtonText: "取消",
        inputType: "textarea",
        inputPlaceholder:
          action === "return" ? "填写退回原因" : "填写审核意见（可选）",
        inputValidator: v =>
          ((action !== "return" || !!v?.trim()) && (v?.length || 0) <= 500) ||
          "请填写有效的审核意见，最多 500 字"
      });
      comment = result.value?.trim() || "";
    } else {
      await ElMessageBox.confirm(
        action === "archive"
          ? "归档后项目只读，已有记录和报告仍可查看。"
          : "提交后等待管理员审核。",
        row.name,
        { confirmButtonText: actions[action], cancelButtonText: "取消" }
      );
    }
  } catch {
    return;
  }
  await save(
    () => editProject("/" + row.id + "/actions", { action, comment }),
    "操作成功"
  );
}
function member(id: number, remove?: number) {
  const path = "/" + id + "/members";
  save(
    () =>
      remove
        ? editProject(path + "/" + remove, undefined, "delete")
        : editProject(path, { username: username.value.trim() }),
    remove ? "成员已移除" : "成员已加入"
  );
}
function enter(row: Project) {
  router.push({
    path:
      row.stage === "archived"
        ? "/evaluation/leaderboard"
        : "/evaluation/tasks",
    query: {
      projectId: row.id,
      tab:
        row.stage === "archived" ? "records" : row.canExecute ? "tasks" : "flow"
    }
  });
}
</script>
<template>
  <el-card v-loading="loading" shadow="never">
    <div class="toolbar">
      <h2>测试项目管理</h2>
      <el-button
        v-if="index.direct"
        @click="router.push('/evaluation/tasks?unassigned=true')"
        >直接测试</el-button
      >
      <el-button v-if="tab !== 'review'" type="primary" @click="open()"
        >新建{{ tab === "self" ? "自测" : "平台" }}项目</el-button
      >
    </div>
    <el-tabs :model-value="tab" @tab-change="v => change(String(v))">
      <el-tab-pane label="平台项目管理" name="platform" />
      <el-tab-pane label="自测项目管理" name="self" />
      <el-tab-pane
        :label="'平台项目提交和审核' + (pending ? ' (' + pending + ')' : '')"
        name="review"
      />
    </el-tabs>
    <div class="toolbar">
      <el-input
        v-model="keyword"
        clearable
        placeholder="搜索项目或负责人"
        style="max-width: 280px"
      />
      <el-button @click="reload">刷新</el-button>
      <span>{{
        tab === "self"
          ? "创建后即可测试，结果仅在项目内展示。"
          : tab === "review"
            ? "待审核项目优先显示，点击项目名称查看说明和审核历史。"
            : "负责人提交项目，由其他管理员审核通过后开展测试。"
      }}</span>
    </div>
    <el-table :data="filtered" row-key="id" empty-text="暂无符合条件的项目">
      <el-table-column label="项目名称" min-width="180">
        <template #default="{ row }"
          ><el-button link type="primary" @click="inspect(row.id)">{{
            row.name
          }}</el-button></template
        >
      </el-table-column>
      <el-table-column label="负责人" prop="owner" width="125" />
      <el-table-column label="状态" width="105"
        ><template #default="{ row }">
          <el-tag
            :type="
              row.stage === 'active'
                ? 'success'
                : row.stage === 'submitted'
                  ? 'warning'
                  : row.stage === 'returned'
                    ? 'danger'
                    : 'info'
            "
            >{{ stages[row.stage] }}</el-tag
          >
        </template></el-table-column
      >
      <el-table-column label="更新时间" width="170"
        ><template #default="{ row }">{{
          stamp(row.updatedAt)
        }}</template></el-table-column
      >
      <el-table-column label="操作" fixed="right" min-width="245"
        ><template #default="{ row }">
          <el-button link type="primary" @click="inspect(row.id)"
            >详情</el-button
          >
          <template
            v-if="row.canManage && ['draft', 'returned'].includes(row.stage)"
          >
            <el-button link type="primary" @click="open(row as Project)"
              >编辑</el-button
            >
            <el-button
              link
              type="primary"
              @click="decide(row as Project, 'submit')"
              >提交审核</el-button
            >
          </template>
          <template v-if="row.canReview">
            <el-button
              link
              type="success"
              @click="decide(row as Project, 'approve')"
              >通过</el-button
            >
            <el-button
              link
              type="danger"
              @click="decide(row as Project, 'return')"
              >退回</el-button
            >
          </template>
          <el-button link type="primary" @click="enter(row as Project)">{{
            row.stage === "archived"
              ? "查看记录"
              : row.canExecute
                ? "进入测试"
                : "查看流程"
          }}</el-button>
          <el-button
            v-if="row.canManage && row.stage === 'active'"
            link
            @click="decide(row as Project, 'archive')"
            >归档</el-button
          >
        </template></el-table-column
      >
    </el-table>
    <el-dialog
      v-model="dialog"
      :title="
        (editing ? '编辑' : '新建') +
        (form.kind === 'self' ? '自测' : '平台') +
        '项目'
      "
      width="min(500px,95vw)"
      append-to-body
    >
      <el-form label-position="top" @submit.prevent="submit">
        <el-form-item label="项目名称" required
          ><el-input
            v-model="form.name"
            maxlength="128"
            placeholder="填写项目名称"
        /></el-form-item>
        <el-form-item label="项目说明"
          ><el-input
            v-model="form.description"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="描述测试目标、范围及验收要求"
        /></el-form-item>
      </el-form>
      <template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="busy" @click="submit"
          >保存</el-button
        ></template
      >
    </el-dialog>
    <el-drawer
      v-model="drawer"
      size="min(520px,95vw)"
      title="项目详情"
      append-to-body
    >
      <template v-if="details">
        <h2>{{ details.project.name }}</h2>
        <p>{{ details.project.description || "暂无项目说明" }}</p>
        <h3>项目成员</h3>
        <p>{{ details.project.owner }}（负责人）</p>
        <el-tag
          v-for="m in details.members"
          :key="m.id"
          class="mr-2 mb-2"
          :closable="
            details.project.canManage && details.project.stage !== 'archived'
          "
          @close="member(details.project.id, m.id)"
          >{{ m.username }}</el-tag
        >
        <div
          v-if="
            details.project.canManage && details.project.stage !== 'archived'
          "
          class="toolbar"
        >
          <el-input
            v-model="username"
            placeholder="输入同一租户下的用户名"
            maxlength="64"
          />
          <el-button
            :disabled="!username.trim() || busy"
            @click="member(details.project.id)"
            >添加成员</el-button
          >
        </div>
        <h3>操作与审核历史</h3>
        <el-timeline
          ><el-timeline-item
            v-for="(e, i) in details.events"
            :key="i"
            :timestamp="stamp(e.createdAt)"
          >
            {{ e.actor }} · {{ actions[e.action] }}
            <p v-if="e.comment">{{ e.comment }}</p>
          </el-timeline-item></el-timeline
        >
      </template>
    </el-drawer>
  </el-card>
</template>
<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.toolbar span,
p {
  font-size: 13px;
  color: var(--el-text-color-secondary);
  overflow-wrap: anywhere;
}
h2 {
  font-size: 18px;
  font-weight: 600;
  margin-right: auto;
}
h3 {
  font-weight: 600;
  margin: 24px 0 12px;
}
p {
  margin: 8px 0 12px;
  white-space: pre-wrap;
}
</style>
