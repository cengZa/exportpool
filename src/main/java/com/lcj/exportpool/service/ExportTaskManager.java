package com.lcj.exportpool.service;

import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.mapper.AttendanceRecordMapper;
import com.lcj.exportpool.mapper.ExportTaskMapper;
import com.lcj.exportpool.model.ExportStatus;
import com.lcj.exportpool.model.ExportTaskContext;
import com.lcj.exportpool.util.CsvWriterUtil;
import com.lcj.exportpool.worker.PageWorker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;

@Slf4j
@Component
public class ExportTaskManager {

    private final ThreadPoolExecutor executor;
    private final ExportTaskMapper exportTaskMapper;
    private final AttendanceRecordMapper attendanceRecordMapper;
    private final ExportProgressReporter progressReporter;
    private final long pageDelayMs;
    private final int configuredParallelism;

    private final Map<Long, ExportTaskContext> tasks = new ConcurrentHashMap<>();

    public ExportTaskManager(ThreadPoolExecutor executor,
                             ExportTaskMapper exportTaskMapper,
                             AttendanceRecordMapper attendanceRecordMapper,
                             ExportProgressReporter progressReporter,
                             @Value("${export.simulate.pageDelayMs:0}") long pageDelayMs,
                             @Value("${export.worker.parallelism:0}") int configuredParallelism) {
        this.executor = executor;
        this.exportTaskMapper = exportTaskMapper;
        this.attendanceRecordMapper = attendanceRecordMapper;
        this.progressReporter = progressReporter;
        this.pageDelayMs = pageDelayMs;
        this.configuredParallelism = configuredParallelism;
    }

    private int resolveParallelism(int remainingPages) {
        int cores = Runtime.getRuntime().availableProcessors();
        int auto = Math.max(1, Math.min(cores * 2, remainingPages));
        if (configuredParallelism <= 0) {
            return auto;
        }
        return Math.max(1, Math.min(configuredParallelism, remainingPages));
    }

    // ========= 新任务创建：之前的逻辑不变 =========
    public ExportTaskContext createTask(int pageSize,
                                        long totalRows,
                                        LocalDateTime startTime,
                                        LocalDateTime endTime,
                                        String baseTmpDir) {
        int totalPages = (int) ((totalRows + pageSize - 1) / pageSize);
        ExportTaskEntity entity = new ExportTaskEntity();
        entity.setBizType("ATTENDANCE_EXPORT");
        entity.setStatus(ExportStatus.INIT);
        entity.setPageSize(pageSize);
        entity.setTotalRows(totalRows);
        entity.setTotalPages(totalPages);
        entity.setDonePages(0);
        entity.setLastDonePage(0);
        entity.setStartTime(startTime);
        entity.setEndTime(endTime);

        Path dir = Paths.get(baseTmpDir, "task-" + System.currentTimeMillis());
        entity.setTmpDir(dir.toString());

        exportTaskMapper.insert(entity);
        Long taskId = entity.getId();

        ExportTaskContext ctx = new ExportTaskContext(
                taskId, pageSize, totalPages, dir, startTime, endTime
        );
        tasks.put(taskId, ctx);
        return ctx;
    }

    // ========= 断点续导的关键：从 DB + 磁盘重建 Context =========
    private ExportTaskContext rebuildContextFromDb(Long taskId) {
        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        if (task == null) {
            throw new IllegalArgumentException("export_task not found: " + taskId);
        }

        Path tmpDir = Paths.get(task.getTmpDir());
        int totalPages = task.getTotalPages();
        int pageSize = task.getPageSize();

        // 1. 扫描 tmpDir 下已有的页文件
        Set<Integer> finishedPages = CsvWriterUtil.scanFinishedPages(tmpDir);

        // 2. 用 finishedPages + DB progress 构造恢复上下文
        ExportTaskContext ctx = new ExportTaskContext(
                task.getId(),
                pageSize,
                totalPages,
                tmpDir,
                task.getStartTime(),
                task.getEndTime(),
                finishedPages,
                task.getDonePages() == null ? 0 : task.getDonePages(),
                task.getLastDonePage() == null ? 0 : task.getLastDonePage()
        );

        // 状态恢复：如果 DB 里是 RUNNING/PAUSED，我们在内存里同步
        ctx.setStatus(task.getStatus());

        tasks.put(taskId, ctx);
        return ctx;
    }

    /**
     * 获取上下文：内存没有时，从 DB + 磁盘重建。
     */
    public ExportTaskContext getOrCreateContext(Long taskId) {
        ExportTaskContext ctx = tasks.get(taskId);
        if (ctx != null) {
            return ctx;
        }
        return rebuildContextFromDb(taskId);
    }

    public void start(Long taskId) {
        ExportTaskContext ctx = getOrCreateContext(taskId);

        if (ctx.getStatus() != ExportStatus.INIT && ctx.getStatus() != ExportStatus.PAUSED) {
            throw new IllegalStateException("only INIT/PAUSED can start, but was: " + ctx.getStatus());
        }

        ctx.setStatus(ExportStatus.RUNNING);
        ctx.getPauseFlag().set(false);
        ctx.getStopFlag().set(false);

        exportTaskMapper.updateStatus(taskId, ExportStatus.RUNNING);
        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        progressReporter.publishStatusEvent(task, "RUNNING");

        int remaining = (int) ctx.getLatch().getCount();
        int parallelism = resolveParallelism(remaining);

        log.info("taskId={} start, totalPages={}, remainingPages={}, parallelism={}",
                taskId, ctx.getTotalPages(), remaining, parallelism);

        for (int i = 0; i < parallelism; i++) {
            executor.submit(new PageWorker(ctx, exportTaskMapper, attendanceRecordMapper, progressReporter, pageDelayMs));
        }

        // ====== 关键：自动收尾（只启动一次）======
        if (ctx.markFinalizerStarted()) {
            executor.submit(() -> finalizeTask(ctx));
        }
    }

    private void finalizeTask(ExportTaskContext ctx) {
        Long taskId = ctx.getTaskId();
        try {
            log.info("taskId={} finalizer waiting latch... remaining={}", taskId, ctx.getLatch().getCount());
            ctx.getLatch().await();

            // 任务被暂停/停止/失败就不合并
            ExportTaskEntity task = exportTaskMapper.selectById(taskId);
            if (task == null) return;

            if (ctx.getStopFlag().get() || ctx.getPauseFlag().get()) {
                log.info("taskId={} finalizer exit (stop={} pause={})", taskId, ctx.getStopFlag().get(), ctx.getPauseFlag().get());
                return;
            }
            if (task.getStatus() == ExportStatus.FAILED || task.getStatus() == ExportStatus.PAUSED) {
                log.info("taskId={} finalizer exit (dbStatus={})", taskId, task.getStatus());
                return;
            }

            Path finalFile = ctx.getTmpDir().resolve("final.csv");
            log.info("taskId={} merge start: {}", taskId, finalFile);
            CsvWriterUtil.mergeCsvFiles(ctx, finalFile);
            log.info("taskId={} merge done: {}", taskId, finalFile);

            // DB 收口：COMPLETED + output_path
            exportTaskMapper.updateCompleted(taskId, ExportStatus.COMPLETED, finalFile.toString());

            ExportTaskEntity doneTask = exportTaskMapper.selectById(taskId);
            progressReporter.publishStatusEvent(doneTask, "COMPLETED");

            ctx.setStatus(ExportStatus.COMPLETED);
        } catch (Exception e) {
            log.error("taskId={} finalize failed", taskId, e);
            exportTaskMapper.updateStatus(taskId, ExportStatus.FAILED);

            ExportTaskEntity failedTask = exportTaskMapper.selectById(taskId);
            if (failedTask != null) {
                progressReporter.publishStatusEvent(failedTask, "FAILED");
            }
            ctx.setStatus(ExportStatus.FAILED);
        } finally {
            // 可选：任务完成后从内存 map 移除，避免内存泄漏
            // tasks.remove(taskId);
        }
    }


    public void resume(Long taskId) {
        ExportTaskContext ctx = getOrCreateContext(taskId);

        if (ctx.getStatus() != ExportStatus.PAUSED && ctx.getStatus() != ExportStatus.RUNNING) {
            // 生产中可以更宽松一点：允许 FAILED 且人工确认后再 resume
            throw new IllegalStateException("only PAUSED/RUNNING can resume, but was: " + ctx.getStatus());
        }

        ctx.getPauseFlag().set(false);
        ctx.setStatus(ExportStatus.RUNNING);
        exportTaskMapper.updateStatus(taskId, ExportStatus.RUNNING);

        int remaining = (int) ctx.getLatch().getCount();
        int parallelism = resolveParallelism(remaining);
        for (int i = 0; i < parallelism; i++) {
            executor.submit(new PageWorker(ctx, exportTaskMapper, attendanceRecordMapper, progressReporter, pageDelayMs));
        }
    }

    public void pause(Long taskId) {
        ExportTaskContext ctx = tasks.get(taskId);
        if (ctx == null) return;
        if (ctx.getStatus() != ExportStatus.RUNNING) return;

        ctx.getPauseFlag().set(true);
        ctx.setStatus(ExportStatus.PAUSED);

        exportTaskMapper.updateStatus(taskId, ExportStatus.PAUSED);
        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        progressReporter.publishStatusEvent(task, "PAUSED");

        log.info("taskId={} PAUSED", taskId);
    }

    public void stop(Long taskId) {
        ExportTaskContext ctx = tasks.get(taskId);
        if (ctx == null) return;

        ctx.getStopFlag().set(true);
        ctx.setStatus(ExportStatus.FAILED);

        exportTaskMapper.updateStatus(taskId, ExportStatus.FAILED);
        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        progressReporter.publishStatusEvent(task, "FAILED");

        log.info("taskId={} FAILED(stop)", taskId);
    }

    public ExportTaskEntity getTaskFromDb(Long taskId) {
        return exportTaskMapper.selectById(taskId);
    }

    public void markCompleted(Long taskId, Path finalFile) {
        exportTaskMapper.updateCompleted(
                taskId,
                ExportStatus.COMPLETED,
                finalFile.toString()
        );

        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        progressReporter.publishStatusEvent(task, "COMPLETED");

        ExportTaskContext ctx = tasks.get(taskId);
        if (ctx != null) {
            ctx.setStatus(ExportStatus.COMPLETED);
        }
    }

}
