package com.aisys.evaluation.service;

import com.aisys.common.core.exception.BusinessException;
import com.aisys.evaluation.dto.WorkspaceDtos.*;
import com.aisys.evaluation.mapper.WorkspaceMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Transactional
public class WorkspaceService {
    private final WorkspaceMapper db;

    public WorkspaceService(WorkspaceMapper db) { this.db = db; }

    static void require(boolean ok, String reason) {
        if (!ok) throw new BusinessException(500011, reason);
    }

    @Transactional(readOnly = true)
    public List<Project> projects() { return db.projects(Actor.current()); }

    private Project get(Actor a, Long id, boolean lock) {
        Project p = db.project(a, id, lock);
        require(p != null, "项目不存在或无权访问");
        return p;
    }

    @Transactional(readOnly = true)
    public Details details(Long id) {
        Actor a = Actor.current();
        return new Details(get(a, id, false), db.members(a, id), db.events(a, id));
    }

    public Long create(ProjectInput input) {
        Actor a = Actor.current();
        Long id = db.create(a, input);
        boolean self = "self".equals(input.kind());
        db.register(a, id, input.kind(), self ? "active" : "draft");
        db.log(a, id, "create", input.name());
        return id;
    }

    public void edit(Long id, ProjectInput input) {
        Actor a = Actor.current();
        Project p = get(a, id, true);
        require(p.canManage() && p.kind().equals(input.kind())
                && List.of("draft","returned").contains(p.stage()), "仅负责人可修改草稿或退回的项目");
        db.edit(a, id, input);
        db.log(a, id, "edit", input.name());
    }

    public void decide(Long id, Decision decision) {
        Actor a = Actor.current();
        Project p = get(a, id, true);
        String next = switch (decision.action()) {
            case "submit" -> {
                require(p.canManage() && "platform".equals(p.kind())
                        && List.of("draft","returned").contains(p.stage()), "当前项目不能提交");
                yield "submitted";
            }
            case "approve", "return" -> {
                require(p.canReview(), "请由其他管理员审核待审项目");
                boolean back = "return".equals(decision.action());
                require(!back || (decision.comment()!=null && !decision.comment().isBlank()), "请填写退回原因");
                yield back ? "returned" : "active";
            }
            case "archive" -> {
                require(p.canManage() && "active".equals(p.stage()), "仅负责人可归档进行中的项目");
                require(!db.unfinished(a, id), "请先处理待运行或运行中的任务");
                yield "archived";
            }
            default -> throw new BusinessException(500011, "未知项目操作");
        };
        db.transition(a, id, next);
        db.log(a, id, decision.action(), decision.comment());
    }

    public void member(Long id, String username, Long remove) {
        Actor a = Actor.current();
        Project p = get(a, id, true);
        require(p.canManage() && !"archived".equals(p.stage()), "仅未归档项目的负责人可管理成员");
        if (remove == null) {
            require(db.addMember(a, id, username)==1, "用户不属于当前租户、已停用或已在项目中");
            db.log(a, id, "join", username);
        } else {
            require(db.removeMember(id, remove)==1, "成员不存在");
            db.log(a, id, "remove", "用户 #" + remove);
        }
    }
}
