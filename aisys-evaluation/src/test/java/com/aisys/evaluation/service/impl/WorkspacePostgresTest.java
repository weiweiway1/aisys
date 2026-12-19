package com.aisys.evaluation.service.impl;

import com.aisys.common.core.context.UserContext;
import com.aisys.common.core.exception.BusinessException;
import com.aisys.common.core.response.ApiResponse;
import com.aisys.common.mq.outbox.EventPublisher;
import com.aisys.evaluation.dto.EvaluationTaskDtos.EvaluationTaskCreateRequest;
import com.aisys.evaluation.dto.WorkspaceDtos.*;
import com.aisys.evaluation.mapper.*;
import com.aisys.evaluation.service.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 指向独立 PostgreSQL 测试库。每例使用临时 schema，事务整体回滚。 */
@EnabledIfEnvironmentVariable(named = "AISYS_TEST_JDBC", matches = "jdbc:postgresql:.*")
class WorkspacePostgresTest {
    private SqlSession session;
    private Statement sql;
    private WorkspaceService projects;
    private EvaluationTaskService tasks;

    private void login(long user) {
        UserContext.set(new UserContext.CurrentUser(user, 1L, user==2 ? List.of("ROLE_TENANT_ADMIN") : List.of(),
                "user"+user, "test", false));
    }

    @BeforeEach void open() throws Exception {
        var ds = new UnpooledDataSource("org.postgresql.Driver", System.getenv("AISYS_TEST_JDBC"),
                System.getenv("PGUSER"), System.getenv("PGPASSWORD"));
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setMapUnderscoreToCamelCase(true);
        for (String name : List.of("EvaluationTask", "EvaluationSubtask", "EvaluationResult", "Benchmark", "Workspace")) {
            String file = "mapper/" + name + "Mapper.xml";
            try (var stream = getClass().getClassLoader().getResourceAsStream(file)) {
                new XMLMapperBuilder(stream, config, file, config.getSqlFragments()).parse();
            }
        }
        session = new SqlSessionFactoryBuilder().build(config).openSession(false);
        sql = session.getConnection().createStatement();
        String schema = "workspace_" + UUID.randomUUID().toString().replace("-", "");
        sql.execute("CREATE SCHEMA " + schema + "; SET LOCAL search_path TO " + schema + "; SET LOCAL app.tenant_id='1'");
        sql.execute("CREATE TABLE aisys_user(id bigint,tenant_id bigint,username text,status text)");
        sql.execute("INSERT INTO aisys_user VALUES(1,1,'owner','active'),(2,1,'reviewer','active'),(3,1,'member','active'),(4,2,'other','active')");
        Path base = Path.of("src/main/resources/db/migration");
        sql.execute(Files.readString(Path.of("../aisys-auth").resolve(base).resolve("V100004__create_project_tables.sql")));
        for (String name : List.of("V500001__create_evaluation_tables.sql","V500002__create_evaluation_report.sql",
                "V500006__evaluation_workspace.sql")) sql.execute(Files.readString(base.resolve(name)));
        sql.execute("INSERT INTO benchmark (tenant_id,name,dataset_version_ids) VALUES(1,'基准','[42]')");
        var mapper = session.getMapper(WorkspaceMapper.class);
        projects = new WorkspaceService(mapper);
        tasks = new EvaluationTaskServiceImpl(session.getMapper(EvaluationTaskMapper.class),
                session.getMapper(EvaluationSubtaskMapper.class),session.getMapper(EvaluationResultMapper.class),
                session.getMapper(BenchmarkMapper.class),mock(EventPublisher.class),
                id -> ApiResponse.success(Map.of("storagePath","model.tar","config",Map.of("imageName","test"))),
                id -> ApiResponse.success(Map.of("storagePath","data.zip")),
                mock(EvaluationReportService.class),new RunHistory(mapper,session.getMapper(EvaluationTaskMapper.class)));
        login(1);
    }

    @AfterEach void close() {
        UserContext.clear();
        if (session != null) {
            session.rollback(true);
            session.close();
        }
    }

    @Test void approvalMembershipAndIsolation() {
        long id = projects.create(new ProjectInput("回归", "", "platform"));
        assertTrue(projects.projects().getFirst().canManage());
        assertThrows(BusinessException.class, () -> tasks.create(new EvaluationTaskCreateRequest(id,null,1L,"test",List.of(8L),null)));
        projects.decide(id, new Decision("submit",null));
        assertThrows(BusinessException.class, () -> projects.decide(id,new Decision("approve","")));
        login(2);
        assertTrue(projects.details(id).project().canReview());
        projects.decide(id,new Decision("return","补充说明"));
        login(1);
        projects.edit(id,new ProjectInput("回归","补充说明","platform"));
        projects.decide(id,new Decision("submit",""));
        login(2);
        projects.decide(id,new Decision("approve","通过"));
        login(1);
        assertThrows(BusinessException.class, () -> projects.member(id,"other",null));
        projects.member(id,"member",null);
        login(3);
        tasks.create(new EvaluationTaskCreateRequest(id,null,1L,"test",List.of(8L),null));
        var details = projects.details(id);
        assertEquals(1,details.members().size());
        assertFalse(details.project().canManage());
        assertEquals("join",details.events().getFirst().action());
        login(1);
        projects.member(id,null,3L);
        login(3);
        assertThrows(BusinessException.class, () -> projects.details(id));
    }

    @Test void directTasksRequirePlatformRoleAndIterationsStayInScope() {
        var direct = new EvaluationTaskCreateRequest(null,null,1L,"初测",List.of(8L),null);
        assertThrows(BusinessException.class, () -> tasks.create(direct));
        login(2);
        assertThrows(BusinessException.class, () -> tasks.create(direct));
        UserContext.set(new UserContext.CurrentUser(2L,1L,List.of("ROLE_PLATFORM_ADMIN"),"reviewer","test",true));
        var first = tasks.create(direct);
        var next = tasks.create(new EvaluationTaskCreateRequest(null,first.id(),1L,"改进",List.of(9L),null));
        assertEquals(first.id(),next.run().previousTaskId());
        assertEquals("初测",next.run().previousTaskName());
        assertEquals(1,next.run().number());
        assertEquals(2,tasks.list(new Filter(null,first.id(),null,true,"tasks",null,null),1,10).total());
        assertThrows(BusinessException.class, () -> tasks.delete(first.id()));
        tasks.start(first.id());
        assertEquals("running",tasks.getById(first.id()).status());
        login(1);
        assertThrows(BusinessException.class, () -> tasks.start(next.id()));
        var project = projects.create(new ProjectInput("项目","","self"));
        assertThrows(BusinessException.class, () -> tasks.create(
                new EvaluationTaskCreateRequest(project,first.id(),1L,"跨项目",List.of(8L),null)));
    }

    @Test void legacyRecordRemainsVisibleAfterFirstRetry() throws Exception {
        UserContext.set(new UserContext.CurrentUser(2L,1L,List.of("ROLE_PLATFORM_ADMIN"),"reviewer","test",true));
        sql.execute("""
                INSERT INTO evaluation_task(tenant_id, name, benchmark_id, model_version_ids, status)
                VALUES(1, '旧任务', 1, '[8]', 'completed')
                """);
        var old = tasks.getById(1L);
        assertEquals(1, old.run().number());
        assertNull(old.run().snapshot());
        var next = tasks.getById(tasks.rerun(1L));
        assertEquals(1L, next.run().rootId());
        assertEquals(2, next.run().number());
        var records = new Filter(null, null, 1L, true, "records", null, null);
        assertEquals(2, tasks.list(records, 1, 10).total());
        assertEquals("旧任务", tasks.getById(1L).name());
        var json = new tools.jackson.databind.ObjectMapper().valueToTree(next.run());
        assertFalse(json.has("snapshot"));
        assertEquals("[42]", json.path("datasetVersionIds").asString());
    }

    @Test void retryKeepsReportAndSnapshot() throws Exception {
        long id = projects.create(new ProjectInput("自测",null,"self"));
        var request = new EvaluationTaskCreateRequest(id,null,1L,"test",List.of(8L),null);
        var first = tasks.create(request);
        var records = new Filter(id,null,null,false,"records",null,null);
        var latest = new Filter(id,null,null,false,"tasks",1L,null);
        assertEquals(0,tasks.list(records,1,10).total());
        tasks.start(first.id());
        assertThrows(BusinessException.class, () -> tasks.rerun(first.id()));
        assertThrows(BusinessException.class, () -> projects.decide(id,new Decision("archive",null)));
        sql.execute("UPDATE evaluation_task SET status='completed'; UPDATE evaluation_subtask SET status='completed'");
        sql.execute("INSERT INTO evaluation_report(tenant_id,evaluation_task_id,content_md) VALUES(1,1,'old')");
        sql.execute("INSERT INTO evaluation_result(tenant_id,evaluation_task_id,model_version_id,benchmark_id,overall_scores) VALUES(1,1,8,1,'{\"f1\":0.8}')");
        sql.execute("UPDATE benchmark SET dataset_version_ids='[77]'");
        session.clearCache();
        long retry = tasks.rerun(first.id());
        assertNotEquals(first.id(),retry);
        assertEquals(2,tasks.list(records,1,10).total());
        var list = tasks.list(latest,1,10);
        assertEquals(1,list.total());
        assertEquals(2,list.items().getFirst().run().number());
        assertEquals("[42]",tasks.getById(retry).run().datasetVersionIds());
        assertEquals(1,tasks.results(first.id()).size());
        assertEquals(1,tasks.leaderboard(latest,"f1").size());
        var global = new Filter(null,null,null,false,"tasks",1L,null);
        assertTrue(tasks.leaderboard(global,"f1").isEmpty());
        assertTrue(sql.executeQuery("SELECT 1 FROM evaluation_report WHERE content_md='old'").next());
        assertThrows(BusinessException.class, () -> tasks.rerun(first.id()));
        login(3);
        assertEquals(0,tasks.list(records,1,10).total());
        assertThrows(BusinessException.class, () -> tasks.getById(first.id()));
        assertThrows(BusinessException.class, () -> tasks.results(first.id()));
        assertTrue(tasks.leaderboard(latest,"f1").isEmpty());
        login(1);
        tasks.stop(retry);
        projects.decide(id,new Decision("archive",null));
        assertTrue(tasks.getById(retry).run().readOnly());
        assertThrows(BusinessException.class, () -> tasks.rerun(retry));
    }
}
