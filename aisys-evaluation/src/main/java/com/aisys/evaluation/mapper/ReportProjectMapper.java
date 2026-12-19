package com.aisys.evaluation.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.Map;

/** 报告的只读项目投影；共享数据库中同时受显式 tenant_id 和 RLS 限制。 */
@Mapper
public interface ReportProjectMapper {
    @Select("SELECT benchmark_snapshot::text FROM evaluation_run WHERE tenant_id=#{tenantId} AND task_id=#{taskId}")
    String snapshot(Long taskId, Long tenantId);

    @Select("SELECT id, name, description, status FROM project WHERE id=#{id} AND tenant_id=#{tenantId}")
    Map<String, Object> selectForReport(@Param("id") Long id, @Param("tenantId") Long tenantId);
}
