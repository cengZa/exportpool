package com.lcj.exportpool.service;


import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.mapper.AttendanceRecordMapper;
import com.lcj.exportpool.mapper.ExportTaskMapper;
import com.lcj.exportpool.model.ExportProgressVO;
import com.lcj.exportpool.model.ExportStatus;
import com.lcj.exportpool.model.ExportTaskContext;
import com.lcj.exportpool.util.CsvWriterUtil;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;

@Service
public class ExportService {

    private final AttendanceRecordMapper attendanceRecordMapper;
    private final ExportTaskManager exportTaskManager;
    private final ExportProgressQueryService progressQueryService;

    public ExportService(AttendanceRecordMapper attendanceRecordMapper,
                         ExportTaskManager exportTaskManager,
                         ExportProgressQueryService progressQueryService) {
        this.attendanceRecordMapper = attendanceRecordMapper;
        this.exportTaskManager = exportTaskManager;
        this.progressQueryService = progressQueryService;
    }


    public Long createAndStartTask(LocalDateTime startTime,
                                   LocalDateTime endTime,
                                   int pageSize,
                                   String tmpDir) {

        long totalRows = attendanceRecordMapper.countByTimeRange(startTime, endTime);

        // 在内存ConcurrentHashMap中创建一个ExportTaskContext对象
        ExportTaskContext ctx = exportTaskManager.createTask(
                pageSize,
                totalRows,
                startTime,
                endTime,
                tmpDir
        );

        exportTaskManager.start(ctx.getTaskId());
        return ctx.getTaskId();
    }

    public void pause(Long taskId) {
        exportTaskManager.pause(taskId);
    }

    public void resume(Long taskId) {
        exportTaskManager.resume(taskId);
    }

    public void stop(Long taskId) {
        exportTaskManager.stop(taskId);
    }

    public ExportProgressVO getProgress(Long taskId) {
        return progressQueryService.queryProgress(taskId);
    }


    public Path waitAndMerge(Long taskId) throws InterruptedException, IOException {
        // 1. 先查 DB（权威状态）
        ExportTaskEntity task = exportTaskManager.getTaskFromDb(taskId);
        if (task == null) {
            throw new IllegalArgumentException("task not found: " + taskId);
        }

        // 2. 如果已经 COMPLETED 且 output_path 存在，直接返回（最常见）
        if (task.getStatus() == ExportStatus.COMPLETED
                && task.getOutputPath() != null) {

            Path finalFile = Path.of(task.getOutputPath());
            if (finalFile.toFile().exists()) {
                return finalFile;
            }
            // 文件不存在 → 继续走兜底逻辑
        }

        // 3. 获取/恢复内存上下文
        ExportTaskContext ctx = exportTaskManager.getOrCreateContext(taskId);

        // 4. 同步等待所有页完成
        ctx.getLatch().await();

        // 5. 再查一次 DB（finalize 线程可能已经完成）
        task = exportTaskManager.getTaskFromDb(taskId);
        if (task.getStatus() == ExportStatus.COMPLETED
                && task.getOutputPath() != null) {

            Path finalFile = Path.of(task.getOutputPath());
            if (finalFile.toFile().exists()) {
                return finalFile;
            }
        }

        // 6. 兜底 merge（极端情况：finalize 线程没跑）
        Path finalFile = ctx.getTmpDir().resolve("final.csv");

        synchronized (ctx) { // 防止并发兜底 merge
            if (!finalFile.toFile().exists()) {
                CsvWriterUtil.mergeCsvFiles(ctx, finalFile);

                // 注意：这里只是兜底
                exportTaskManager.markCompleted(taskId, finalFile);
            }
        }

        return finalFile;
    }


    public Optional<Path> getFinalFileIfExists(Long taskId) {
        ExportTaskContext ctx = exportTaskManager.getOrCreateContext(taskId);
        if (ctx == null) return Optional.empty();
        Path finalFile = ctx.getTmpDir().resolve("final.csv");
        if (finalFile.toFile().exists()) {
            return Optional.of(finalFile);
        }
        return Optional.empty();
    }
}