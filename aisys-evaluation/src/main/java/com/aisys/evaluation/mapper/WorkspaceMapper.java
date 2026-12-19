package com.aisys.evaluation.mapper;

import com.aisys.evaluation.dto.WorkspaceDtos.*;
import com.aisys.evaluation.entity.EvaluationTask;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface WorkspaceMapper {
    @Select(value = """
            INSERT INTO project(tenant_id,name,description,created_by)
            VALUES(#{a.tenant},#{input.name},#{input.description},#{a.user}) RETURNING id
            """, affectData = true)
    Long create(Actor a, ProjectInput input);

    @Insert("INSERT INTO evaluation_project(tenant_id,project_id,kind,stage) VALUES(#{a.tenant},#{id},#{kind},#{stage})")
    void register(Actor a, Long id, String kind, String stage);

    @Update("UPDATE project SET name=#{input.name}, description=#{input.description}, updated_at=now() WHERE id=#{id} AND tenant_id=#{a.tenant}")
    void edit(Actor a, Long id, ProjectInput input);

    @Update("UPDATE evaluation_project SET stage=#{stage},updated_at=now() WHERE project_id=#{id} AND tenant_id=#{a.tenant}")
    void transition(Actor a, Long id, String stage);

    @Insert("""
            INSERT INTO evaluation_project_event(tenant_id,project_id,actor_id,action,comment)
            VALUES(#{a.tenant},#{id},#{a.user},#{action},#{comment})
            """)
    void log(Actor a, Long id, String action, String comment);

    @Select("""
            SELECT e.action, u.username, e.comment, e.created_at FROM evaluation_project_event e
            LEFT JOIN aisys_user u ON u.id=e.actor_id AND u.tenant_id=e.tenant_id
            WHERE e.tenant_id=#{a.tenant} AND e.project_id=#{id} ORDER BY e.id DESC
            """)
    List<Activity> events(Actor a, Long id);

    @Select("""
            SELECT u.id, u.username, m.role FROM project_member m
            JOIN aisys_user u ON u.id=m.user_id AND u.tenant_id=#{a.tenant}
            WHERE m.project_id=#{id} ORDER BY u.username
            """)
    List<Member> members(Actor a, Long id);

    @Insert("""
            INSERT INTO project_member(project_id,user_id,role)
            SELECT #{id}, id, 'member' FROM aisys_user
            WHERE tenant_id=#{a.tenant} AND username=#{username} AND status='active' AND id<>#{a.user}
            ON CONFLICT DO NOTHING
            """)
    int addMember(Actor a, Long id, String username);

    @Delete("DELETE FROM project_member WHERE project_id=#{id} AND user_id=#{member} AND role='member'")
    int removeMember(Long id, Long member);

    @Select("""
            SELECT EXISTS (SELECT 1 FROM evaluation_task t
            WHERE t.tenant_id=#{a.tenant} AND t.project_id=#{id}
            AND t.status IN ('pending','running','queued'))
            """)
    boolean unfinished(Actor a, Long id);

    List<Project> projects(@Param("a") Actor a);
    Project project(Actor a, Long id, boolean lock);
    @Select("SELECT EXISTS (SELECT 1 FROM evaluation_run WHERE tenant_id=#{tenant} AND previous_task_id=#{task})")
    boolean hasSuccessor(Long tenant, Long task);

    @Insert("""
            INSERT INTO evaluation_run(tenant_id,task_id,root_id,run_no,previous_task_id,series_id,benchmark_snapshot)
            VALUES(#{tenant},#{task},#{root},#{number},#{previous},#{series},CAST(#{snapshot} AS JSONB))
            """)
    void addRun(Long tenant, Long task, Long root, int number, Long previous, Long series, String snapshot);

    @Update("""
            UPDATE evaluation_run SET benchmark_snapshot=CAST(#{snapshot} AS JSONB)
            WHERE tenant_id=#{tenant} AND task_id=#{task} AND benchmark_snapshot IS NULL
            """)
    void saveSnapshot(Long tenant, Long task, String snapshot);

    @Select("SELECT max(run_no) FROM evaluation_run WHERE tenant_id=#{tenant} AND root_id=#{root}")
    Integer latest(Long tenant, Long root);

    Run run(Actor a, Long task);
    List<EvaluationTask> page(Actor a, Filter f, int offset, int size);
    long count(Actor a, Filter f);
    List<Long> rankedResults(Actor a, Filter f);
}
