import type { RouteRecordRaw } from "vue-router";
import { buildHierarchyTree } from "@/utils/tree";
import { menuTitleOverrides, workbenchTitle } from "./menuTitles";

function menuSection(
  path: string,
  title: string,
  icon: string,
  items: RouteRecordRaw[]
): RouteRecordRaw | undefined {
  const children = items.filter(Boolean);
  const first = children[0];
  if (!first) return;

  if (children.length === 1 && first.meta.title !== title) {
    children[0] = { ...first, meta: { ...first.meta, showParent: true } };
  }

  return { path, meta: { title, icon }, redirect: first.path, children };
}

// 仅重组已通过权限过滤的导航，路由注册仍使用服务下发的菜单树。
export function layoutMenus(visibleMenus: RouteRecordRaw[]): RouteRecordRaw[] {
  const byPath = new Map(visibleMenus.map(menu => [menu.path, menu]));
  function take(path: string) {
    const menu = byPath.get(path);
    byPath.delete(path);
    return menu;
  }

  const workbench = take("/");
  const model = take("/model");
  const dataset = take("/dataset");
  const workbenchPages = (workbench?.children ?? []).map(page =>
    page.path === "/dashboard" && (model || dataset)
      ? { ...page, meta: { ...page.meta, title: "menus.workbenchOverview" } }
      : page
  );

  const evaluation = take("/evaluation");
  const training = take("/training");
  const systemEvaluation = take("/system-evaluation");
  const resources = take("/resources");
  const storage = take("/storage");
  const system = take("/system");
  const systemPages = system?.children ?? [];
  const userPaths = new Set([
    "/system/users",
    "/system/tenants",
    "/system/roles"
  ]);
  const userPages = systemPages
    .filter(page => userPaths.has(page.path))
    .map(page =>
      page.path === "/system/users"
        ? { ...page, meta: { ...page.meta, title: "用户列表" } }
        : page
    );

  return buildHierarchyTree(
    [
      menuSection("/", workbenchTitle, "ri/dashboard-2-line", [
        ...workbenchPages,
        model,
        dataset
      ]),
      menuSection(
        "/evaluation",
        menuTitleOverrides.get("/evaluation"),
        "ri/bar-chart-2-line",
        [...(evaluation?.children ?? []), training]
      ),
      systemEvaluation,
      menuSection(
        "/user-management",
        "用户管理",
        "ri/user-voice-line",
        userPages
      ),
      menuSection(
        "/system",
        menuTitleOverrides.get("/system"),
        "ri/settings-3-line",
        [
          resources,
          storage,
          ...systemPages.filter(page => !userPaths.has(page.path)),
          ...byPath.values()
        ]
      )
    ].filter(Boolean)
  );
}
