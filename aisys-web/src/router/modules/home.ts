import { workbenchTitle } from "../menuTitles";

const Layout = () => import("@/layout/index.vue");

export default {
  path: "/",
  name: "Home",
  component: Layout,
  redirect: "/dashboard",
  meta: {
    icon: "ri/dashboard-2-line",
    title: workbenchTitle,
    rank: 0
  },
  children: [
    {
      path: "/dashboard",
      name: "Dashboard",
      component: () => import("@/views/home/index.vue"),
      meta: {
        title: workbenchTitle,
        keepAlive: true
      }
    }
  ]
} satisfies RouteConfigsTable;
