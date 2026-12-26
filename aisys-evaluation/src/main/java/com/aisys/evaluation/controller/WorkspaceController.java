package com.aisys.evaluation.controller;

import com.aisys.common.core.response.ApiResponse;
import com.aisys.evaluation.dto.WorkspaceDtos.*;
import com.aisys.evaluation.service.WorkspaceService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/evaluation/projects")
public class WorkspaceController {
    private final WorkspaceService projects;

    public WorkspaceController(WorkspaceService projects) { this.projects = projects; }

    @GetMapping
    public ApiResponse<Index> projects() {
        return ApiResponse.success(new Index(projects.projects(), Actor.current().direct()));
    }

    @GetMapping("/{id}")
    public ApiResponse<Details> details(@PathVariable Long id) {
        return ApiResponse.success(projects.details(id));
    }

    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody ProjectInput input) {
        return ApiResponse.success(projects.create(input));
    }

    @PutMapping("/{id}")
    public ApiResponse<Void> edit(@PathVariable Long id, @Valid @RequestBody ProjectInput input) {
        projects.edit(id, input);
        return ApiResponse.success();
    }

    @PostMapping("/{id}/actions")
    public ApiResponse<Void> decide(@PathVariable Long id, @Valid @RequestBody Decision input) {
        projects.decide(id, input);
        return ApiResponse.success();
    }

    @PostMapping("/{id}/members")
    public ApiResponse<Void> addMember(@PathVariable Long id, @Valid @RequestBody MemberInput input) {
        projects.member(id, input.username(), null);
        return ApiResponse.success();
    }

    @DeleteMapping("/{id}/members/{member}")
    public ApiResponse<Void> removeMember(@PathVariable Long id, @PathVariable Long member) {
        projects.member(id, null, member);
        return ApiResponse.success();
    }
}
