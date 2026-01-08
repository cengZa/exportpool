package com.lcj.exportpool;

import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.mapper.ExportTaskMapper;
import com.lcj.exportpool.model.ExportProgressVO;
import com.lcj.exportpool.model.ExportStatus;
import com.lcj.exportpool.model.ExportTaskCreateRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "export.simulate.pageDelayMs=300",
                "export.worker.parallelism=1"
        })
class ExportFlowIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ExportTaskMapper exportTaskMapper;

    private LocalDateTime startTime;
    private LocalDateTime endTime;

    @BeforeEach
    void seedAttendanceRecords() {
        endTime = LocalDateTime.now().minusMinutes(5);
        startTime = endTime.minusHours(2);

        jdbcTemplate.update(
                "DELETE FROM attendance_record WHERE punch_time >= ? AND punch_time <= ?",
                startTime, endTime
        );

        int rows = 80;
        for (int i = 0; i < rows; i++) {
            LocalDateTime punchTime = startTime.plusSeconds(i * 30L);
            jdbcTemplate.update(
                    "INSERT INTO attendance_record " +
                            "(user_id, user_no, user_name, device_id, campus_id, building_id, direction, punch_time, result) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    1000L + i,
                    "U" + i,
                    "User" + i,
                    1L,
                    1L,
                    1L,
                    1,
                    punchTime,
                    0
            );
        }
    }

    @Test
    void exportFlow_pause_resume_complete() throws Exception {
        ExportTaskCreateRequest req = new ExportTaskCreateRequest();
        req.setStartTime(startTime);
        req.setEndTime(endTime);
        req.setPageSize(10);
        req.setTmpDir("tmp-export-idea");

        Long taskId = restTemplate.postForObject("/api/export/start", req, Long.class);
        assertNotNull(taskId, "taskId should not be null");

        ExportProgressVO p0 = getProgress(taskId);
        assertEquals(0, p0.getDonePages(), "donePages should start at 0");
        assertTrue(p0.getTotalPages() >= 5, "totalPages should be >= 5 for this test");

        awaitUntil(
                () -> getProgress(taskId),
                p -> p.getDonePages() > 0,
                Duration.ofSeconds(10),
                Duration.ofMillis(200),
                "donePages did not start growing"
        );

        awaitUntil(
                () -> getProgress(taskId),
                p -> p.getDonePages() >= 5,
                Duration.ofSeconds(20),
                Duration.ofMillis(200),
                "donePages did not reach 5"
        );

        restTemplate.postForEntity("/api/export/{taskId}/pause", null, Void.class, taskId);

        ExportProgressVO paused = awaitUntil(
                () -> getProgress(taskId),
                p -> p.getStatus() == ExportStatus.PAUSED,
                Duration.ofSeconds(5),
                Duration.ofMillis(200),
                "status did not become PAUSED"
        );

        int doneAtPause = paused.getDonePages();

        Thread.sleep(2000);
        ExportProgressVO afterPauseWait = getProgress(taskId);
        int delta = afterPauseWait.getDonePages() - doneAtPause;
        assertTrue(delta <= 1, "donePages grew too much while paused, delta=" + delta);

        restTemplate.postForEntity("/api/export/{taskId}/resume", null, Void.class, taskId);

        awaitUntil(
                () -> getProgress(taskId),
                p -> p.getDonePages() > doneAtPause,
                Duration.ofSeconds(20),
                Duration.ofMillis(200),
                "donePages did not continue growing after resume"
        );

        awaitUntil(
                () -> getProgress(taskId),
                p -> p.getStatus() == ExportStatus.COMPLETED
                        && p.getDonePages() == p.getTotalPages()
                        && p.getLastDonePage() == p.getTotalPages(),
                Duration.ofSeconds(60),
                Duration.ofMillis(300),
                "task did not complete with all pages done"
        );

        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        assertNotNull(task, "export_task should exist for taskId=" + taskId);

        Path finalFile = Paths.get(task.getTmpDir()).resolve("final.csv");
        assertTrue(Files.exists(finalFile), "final.csv not found: " + finalFile);
        assertTrue(Files.size(finalFile) > 0, "final.csv should not be empty");
    }

    private ExportProgressVO getProgress(Long taskId) {
        ExportProgressVO vo = restTemplate.getForObject("/api/export/{taskId}/progress", ExportProgressVO.class, taskId);
        assertNotNull(vo, "progress response should not be null");
        return vo;
    }

    private <T> T awaitUntil(Supplier<T> supplier,
                             Predicate<T> condition,
                             Duration timeout,
                             Duration interval,
                             String failureMessage) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        T lastValue = null;
        while (System.currentTimeMillis() < deadline) {
            lastValue = supplier.get();
            if (condition.test(lastValue)) {
                return lastValue;
            }
            try {
                Thread.sleep(interval.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        fail(failureMessage + "; lastValue=" + lastValue);
        return lastValue;
    }
}
