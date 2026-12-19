import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import dayjs from "dayjs";
import {
  listProjects,
  type ProjectIndex,
  type Scope
} from "@/api/evaluationWorkspace";

export const stages = {
  draft: "草稿",
  submitted: "待审核",
  returned: "已退回",
  active: "进行中",
  archived: "已归档"
};
export const actions: Record<string, string> = {
  create: "创建项目",
  edit: "修改项目",
  submit: "提交审核",
  approve: "审核通过",
  return: "退回修改",
  join: "添加成员",
  remove: "移除成员",
  archive: "归档项目"
};
export const stamp = (value?: string) =>
  value ? dayjs(value).format("YYYY-MM-DD HH:mm") : "—";
export function showError(error: unknown) {
  ElMessage.error(
    error instanceof Error ? error.message : "请求失败，请刷新重试"
  );
}
export function useProjects() {
  const index = ref<ProjectIndex>({ items: [], direct: false });
  const ready = ref(false);
  const loading = ref(false);
  async function reload() {
    loading.value = true;
    try {
      index.value = await listProjects();
      ready.value = true;
    } catch (error) {
      showError(error);
    } finally {
      loading.value = false;
    }
  }
  onMounted(reload);
  return { index, ready, loading, reload };
}

export function useScope() {
  const route = useRoute();
  const router = useRouter();
  const scope = computed<Scope>(() => ({
    projectId: Number(route.query.projectId) || undefined,
    unassigned: route.query.unassigned === "true" || undefined,
    seriesId: Number(route.query.seriesId) || undefined,
    rootId: Number(route.query.rootId) || undefined
  }));
  function change(
    tab: string,
    extra: Record<string, number | string | undefined> = {}
  ) {
    return router.replace({
      path: route.path,
      query: {
        ...route.query,
        tab,
        previous: undefined,
        page: undefined,
        ...extra
      }
    });
  }
  return { scope, change, route, router };
}
