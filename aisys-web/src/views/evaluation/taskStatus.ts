type StatusTag = "info" | "warning" | "success" | "danger";

const statuses: Record<string, { type: StatusTag; label: string }> = {
  PENDING: { type: "info", label: "待运行" },
  RUNNING: { type: "warning", label: "运行中" },
  COMPLETED: { type: "success", label: "已完成" },
  COMPLETED_WITH_ERRORS: { type: "warning", label: "部分完成" },
  FAILED: { type: "danger", label: "失败" },
  CANCELED: { type: "info", label: "已取消" },
  CANCELLED: { type: "info", label: "已取消" },
  STOPPED: { type: "info", label: "已停止" },
  QUEUED: { type: "info", label: "排队中" },
  SUCCESS: { type: "success", label: "已完成" }
};

export function statusOf(status?: string): { type: StatusTag; label: string } {
  return (
    statuses[status?.toUpperCase() ?? ""] ?? {
      type: "info",
      label: status || "-"
    }
  );
}

export function canViewReport(status?: string) {
  return ["COMPLETED", "COMPLETED_WITH_ERRORS"].includes(
    status?.toUpperCase() ?? ""
  );
}
