package com.aisys.evaluation.dto;

import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class WorkspaceDtos {
    private WorkspaceDtos() {}

    public record Actor(Long tenant, Long user, boolean reviewer, boolean direct) {
        public static Actor current() {
            var u = UserContext.get();
            if (u == null || u.tenantId() == null || u.userId() == null)
                throw new BusinessException(500010, "请使用租户账号访问测试项目");
            return new Actor(u.tenantId(), u.userId(), u.isPlatformAdmin()
                    || u.hasRole("ROLE_PLATFORM_ADMIN") || u.hasRole("ROLE_TENANT_ADMIN"), u.isPlatformAdmin());
        }
    }

    public record ProjectInput(@NotBlank @Size(max=128) String name,
                               @Size(max=500) String description,
                               @NotBlank @Pattern(regexp="platform|self") String kind) {}
    public record Decision(@NotBlank String action, @Size(max=500) String comment) {}
    public record MemberInput(@NotBlank @Size(max=64) String username) {}
    public record Project(Long id, String name, String description, String kind, String stage,
                          Long ownerId, String owner, Instant updatedAt, boolean canManage,
                          boolean canReview, boolean canExecute) {}
    public record Index(List<Project> items, boolean direct) {}
    public record Member(Long id, String username, String role) {}
    public record Activity(String action, String actor, String comment, Instant createdAt) {}
    public record Details(Project project, List<Member> members, List<Activity> events) {}
    public record Run(Long rootId, int number, Long previousTaskId, String previousTaskName, Long seriesId,
                      String projectName, boolean readOnly, @com.fasterxml.jackson.annotation.JsonIgnore String snapshot) {
        @com.fasterxml.jackson.annotation.JsonProperty
        public String datasetVersionIds() {
            return snapshot == null ? null : (String) com.aisys.evaluation.util.EvalJson.toMap(snapshot).get("datasetVersionIds");
        }
    }
    public record Filter(Long projectId, Long seriesId, Long rootId, boolean unassigned,
                         String view, Long benchmarkId, String status) {}
}
