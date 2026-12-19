-- 扩展认证服务的项目，保留原项目和任务表。服务独立启动，跨服务表不建外键。
CREATE TABLE evaluation_project (
    project_id BIGINT PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('platform', 'self')),
    stage TEXT NOT NULL CHECK (stage IN ('draft','submitted','returned','active','archived')),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, project_id)
);

CREATE TABLE evaluation_project_event (
    id BIGSERIAL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    project_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    action TEXT NOT NULL,
    comment VARCHAR(500),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, project_id) REFERENCES evaluation_project(tenant_id, project_id)
);
CREATE INDEX idx_eval_event_project ON evaluation_project_event(tenant_id, project_id, id DESC);

-- 一次执行仍然用原有任务、子任务和报告。首次执行前只登记归属，记录页按启动时间筛选。
CREATE TABLE evaluation_run (
    task_id BIGINT PRIMARY KEY REFERENCES evaluation_task(id) ON DELETE CASCADE,
    tenant_id BIGINT NOT NULL,
    root_id BIGINT NOT NULL REFERENCES evaluation_task(id),
    run_no INTEGER NOT NULL CHECK (run_no > 0),
    previous_task_id BIGINT REFERENCES evaluation_task(id),
    series_id BIGINT NOT NULL REFERENCES evaluation_task(id),
    benchmark_snapshot JSONB,
    UNIQUE (tenant_id, root_id, run_no)
);
CREATE INDEX idx_eval_run_series ON evaluation_run(tenant_id, series_id);

DO $$
DECLARE
    tab TEXT;
BEGIN
    FOREACH tab IN ARRAY ARRAY['evaluation_project','evaluation_project_event','evaluation_run']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tab);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tab);
        EXECUTE format('CREATE POLICY tenant_isolation ON %I
            USING (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint)
            WITH CHECK (tenant_id = NULLIF(current_setting(''app.tenant_id'', true), '''')::bigint)', tab);
    END LOOP;
END $$;
