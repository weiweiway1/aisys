import { http } from "@/utils/http";
import type { RequestMethods } from "@/utils/http/types";

export interface Project {
  id: number;
  name: string;
  kind: "platform" | "self";
  description?: string;
  stage: "draft" | "submitted" | "returned" | "active" | "archived";
  owner: string;
  updatedAt: string;
  canManage: boolean;
  canReview: boolean;
  canExecute: boolean;
}

export interface ProjectDetails {
  project: Project;
  members: { id: number; username: string }[];
  events: {
    actor: string;
    action: string;
    comment?: string;
    createdAt: string;
  }[];
}

export interface ProjectIndex {
  items: Project[];
  direct: boolean;
}

export interface Scope {
  projectId?: number;
  unassigned?: boolean;
  seriesId?: number;
  rootId?: number;
}

export interface Task {
  id: number;
  projectId?: number;
  name: string;
  status: string;
  benchmarkName: string;
  benchmarkId: number;
  modelVersionIds: number[];
  progress: number;
  startedAt?: string;
  completedAt?: string;
  createdAt: string;
  createdBy?: number;
  run: {
    rootId: number;
    number: number;
    seriesId: number;
    previousTaskId?: number;
    previousTaskName?: string;
    projectName?: string;
    readOnly: boolean;
    datasetVersionIds?: string;
  };
  subtasks: {
    id: number;
    modelVersionId: number;
    status: string;
    errorMessage?: string;
    assignedNodeId?: number;
  }[];
}

export type View = "tasks" | "records" | "reports";

async function request<T>(method: RequestMethods, path: string, data?: object) {
  const res = await http.request<{ code: number; message?: string; data: T }>(
    method,
    "/api/v1/evaluation/" + path,
    method === "get" ? { params: data } : { data }
  );
  if (res.code !== 0) throw new Error(res.message || "请求失败");
  return res.data;
}

export const listProjects = () => request<ProjectIndex>("get", "projects");
export const getProject = (id: number) =>
  request<ProjectDetails>("get", "projects/" + id);
export const editProject = (
  path: string,
  data?: object,
  method: RequestMethods = "post"
) => request<void>(method, "projects" + path, data);
export const getTask = (id: number) => request<Task>("get", "tasks/" + id);
export const listRuns = (scope: Scope, view: View, page = 1, size = 10) =>
  request<{ items: Task[]; total: number }>("get", "tasks", {
    ...scope,
    view,
    page,
    size
  });
export const stopTask = (id: number) =>
  request<void>("post", "tasks/" + id + "/stop");
