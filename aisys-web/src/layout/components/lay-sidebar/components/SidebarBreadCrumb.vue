<script setup lang="ts">
import { getMenuTitle } from "@/router/menuTitles";
import { useRoute } from "vue-router";
import { computed } from "vue";
import { getParentPaths, findRouteByPath } from "@/router/utils";
import { usePermissionStoreHook } from "@/store/modules/permission";

const route = useRoute();
const permissionStore = usePermissionStoreHook();

const levelList = computed(() => {
  const menus = permissionStore.wholeMenus;
  const currentMenu = findRouteByPath(route.path, menus);
  const currentTitle = getMenuTitle(currentMenu ?? route);
  const activePath = route.meta.activePath ?? route.path;
  const parents = getParentPaths(activePath, menus).flatMap(path => {
    const menu = findRouteByPath(path, menus);
    const title = getMenuTitle(menu);
    const to =
      typeof menu.redirect === "function" ? path : menu.redirect ?? path;
    return title && title !== currentTitle
      ? [{ path, title, to }]
      : [];
  });

  return currentTitle
    ? [...parents, { path: route.path, title: currentTitle, to: route.fullPath }]
    : parents;
});
</script>

<template>
  <el-breadcrumb class="leading-12.5! select-none" separator="/">
    <transition-group name="breadcrumb">
      <el-breadcrumb-item
        v-for="item in levelList"
        :key="item.path"
        :to="item.to"
        class="inline! items-stretch!"
      >
        {{ item.title }}
      </el-breadcrumb-item>
    </transition-group>
  </el-breadcrumb>
</template>
