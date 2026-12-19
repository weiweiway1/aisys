package com.aisys.evaluation.service;

import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import com.aisys.evaluation.constant.EvaluationErrorCode;
import com.aisys.evaluation.dto.WorkspaceDtos.*;
import com.aisys.evaluation.entity.Benchmark;
import com.aisys.evaluation.entity.EvaluationTask;
import com.aisys.evaluation.mapper.EvaluationTaskMapper;
import com.aisys.evaluation.mapper.WorkspaceMapper;
import com.aisys.evaluation.util.EvalJson;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;

import java.util.Objects;

import static com.aisys.evaluation.service.WorkspaceService.require;

/** 在任务服务的事务内维护前后任务关联和执行历史。 */
@Service
public class RunHistory {
    private final WorkspaceMapper db;
    private final EvaluationTaskMapper tasks;

    public RunHistory(WorkspaceMapper db, EvaluationTaskMapper tasks) {
        this.db = db;
        this.tasks = tasks;
    }

    public WorkspaceMapper queries() { return db; }

    public Run read(EvaluationTask task) {
        if (UserContext.getUserId() == null && task.getProjectId() == null)
            return new Run(task.getId(), 1, null, null, task.getId(), null, false, null);
        Run run = db.run(Actor.current(), task.getId());
        if (run == null) throw new BusinessException(EvaluationErrorCode.EVALUATION_TASK_NOT_FOUND);
        return run;
    }

    public void checkProject(Long project) {
        Actor a = Actor.current();
        if (project == null) {
            require(a.direct(), "请选择进行中的平台项目或自测项目");
            return;
        }
        Project p = db.project(a, project, true);
        require(p != null && p.canExecute(), "请确认项目已通过审核、未归档且您属于项目组");
    }

    public Run writable(EvaluationTask task) {
        Run run = read(task);
        require(!run.readOnly(), "无权操作或项目已归档");
        if (run.projectName() != null) checkProject(task.getProjectId());
        return run;
    }

    public void checkDeletion(EvaluationTask task) {
        writable(task);
        require(!db.hasSuccessor(task.getTenantId(), task.getId()), "该任务已被后续迭代引用");
    }

    /** 迭代有独立的任务组，可调整参数。复测留在原任务组，并继承首次执行配置。 */
    public void register(EvaluationTask task, Long previousId, Run retry) {
        Long tenant = task.getTenantId();
        if (retry != null) {
            db.addRun(tenant, task.getId(), retry.rootId(), retry.number()+1, retry.previousTaskId(),
                    retry.seriesId(), retry.snapshot());
            return;
        }
        Long series = task.getId();
        if (previousId != null) {
            var parent = tasks.selectByIdAndTenant(previousId, tenant);
            require(parent != null && !previousId.equals(task.getId())
                    && Objects.equals(parent.getProjectId(), task.getProjectId()), "上一任务不存在或不属于同一项目");
            series = read(parent).seriesId();
        }
        db.addRun(tenant, task.getId(), task.getId(), 1, previousId, series, null);
    }

    public Run forRetry(EvaluationTask task) {
        Run run = writable(task);
        Integer latest = db.latest(task.getTenantId(), run.rootId());
        require(latest == null || latest == run.number(), "已有更新的执行，请刷新任务列表");
        return run;
    }

    /** 老任务没有快照时，首次复测使用当前基准，不修改既有记录。 */
    public Benchmark onStart(EvaluationTask task, Benchmark current) {
        Run run = writable(task);
        if (run.snapshot() != null) return restore(run.snapshot());
        require(current != null && "active".equalsIgnoreCase(current.getStatus()), "评测基准不可用");
        if (db.latest(task.getTenantId(), run.rootId()) == null) register(task, null, null);
        db.saveSnapshot(task.getTenantId(), task.getId(), EvalJson.toJson(current));
        return current;
    }

    public static Benchmark restore(String snapshot) {
        Benchmark benchmark = EvalJson.fromJson(snapshot, new TypeReference<Benchmark>() {});
        require(benchmark != null, "无法读取运行时的评测基准");
        return benchmark;
    }
}
