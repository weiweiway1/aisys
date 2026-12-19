import { transformI18n } from "@/plugins/i18n";

export const workbenchTitle = "menus.workbench";

// 认证服务负责菜单和权限，验收名称按原路由在前端统一展示。
export const menuTitleOverrides = new Map<string, string>([
  ["/dashboard", workbenchTitle],
  ["/model/list", "模型文件及测评记录管理"],
  ["/dataset/list", "数据集资源管理"],
  ["/dataset/detail/:id", "数据集文件和条目管理"],
  ["/training", "模型训练"],
  ["/training/monitor/:id", "训练任务详情"],
  ["/evaluation", "算法模型测评"],
  ["/evaluation/benchmarks", "测评基准"],
  ["/evaluation/tasks", "测试任务管理"],
  ["/evaluation/leaderboard", "测试结果管理"],
  ["/system", "配置管理"]
]);

export function getMenuTitle(item: {
  path?: string;
  meta?: { title?: string };
}) {
  return transformI18n(menuTitleOverrides.get(item.path) ?? item.meta?.title);
}
