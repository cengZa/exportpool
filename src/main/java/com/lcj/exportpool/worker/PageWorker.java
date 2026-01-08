package com.lcj.exportpool.worker;

import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.mapper.AttendanceRecordMapper;
import com.lcj.exportpool.mapper.ExportTaskMapper;
import com.lcj.exportpool.model.ExportProgressMessage;
import com.lcj.exportpool.model.ExportStatus;
import com.lcj.exportpool.model.ExportTaskContext;
import com.lcj.exportpool.service.ExportProgressReporter;
import com.lcj.exportpool.util.CsvWriterUtil;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;


@Slf4j
public class PageWorker implements Runnable {

    private final ExportTaskContext ctx;
    private final ExportTaskMapper exportTaskMapper;
    private final AttendanceRecordMapper attendanceRecordMapper;
    private final ExportProgressReporter progressReporter;
    private final long pageDelayMs;


    public PageWorker(ExportTaskContext ctx,
                      ExportTaskMapper exportTaskMapper,
                      AttendanceRecordMapper attendanceRecordMapper,
                      ExportProgressReporter progressReporter,
                      long pageDelayMs) {
        this.ctx = ctx;
        this.exportTaskMapper = exportTaskMapper;
        this.attendanceRecordMapper = attendanceRecordMapper;
        this.progressReporter = progressReporter;
        this.pageDelayMs = pageDelayMs;
    }

    @Override
    public void run() {
        try {
            workLoop();
        } catch (IOException e) {
            log.error(e.getMessage(), e);
        }
    }

    private void workLoop() throws IOException {

        while (true) {
            if (ctx.getStopFlag().get() || ctx.getPauseFlag().get()) {
                return;
            }
            Integer pageNo = ctx.getPageQueue().poll();
            if (pageNo == null) {
                return;
            }

            // for log
            long t0 = System.currentTimeMillis();

            try {
                log.info("taskId={} pageNo={} start", ctx.getTaskId(), pageNo);

                handleOnePage(pageNo);
            } catch (Exception e) {
                // 1) æ ‡è®°ä»»åŠ¡å¤±è´¥ï¼ˆMVPï¼šä»»ä½•é¡µå¤±è´¥éƒ½å¤±è´¥ï¼‰
                ctx.getStopFlag().set(true);

                exportTaskMapper.updateStatus(ctx.getTaskId(), ExportStatus.valueOf(ExportStatus.FAILED.name()));
                // å¯é€‰ï¼šè®°å½•å¤±è´¥é¡µï¼ˆä½ å¯ä»¥åœ¨ export_task åŠ?fail_pagesï¼Œæˆ–å•ç‹¬è¡?å­—æ®µï¼?
                log.error("taskId={} pageNo={} export failed", ctx.getTaskId(), pageNo, e);

                // 2) æŽ¨é€?FAILED çŠ¶æ€åˆ° Redisï¼ˆå¦‚æžœä½ å·²åš reporterï¼?
                ExportTaskEntity task = exportTaskMapper.selectById(ctx.getTaskId());
                progressReporter.updateMeta(task);

                ExportProgressMessage msg = new ExportProgressMessage();
                msg.setTaskId(ctx.getTaskId());
                msg.setStatus(ExportStatus.FAILED.name());
                msg.setDonePages(task.getDonePages());
                msg.setTotalPages(task.getTotalPages());
                msg.setLastDonePage(task.getLastDonePage());
                msg.setPhase("FAILED");
                progressReporter.publishProgress(msg);
            } finally {
                ctx.getLatch().countDown();
                log.info("taskId={} pageNo={} end cost={}ms", ctx.getTaskId(), pageNo, System.currentTimeMillis()-t0);
            }
        }
    }

    private void handleOnePage(int pageNo) throws IOException {

        Path pageFile = ctx.getTmpDir().resolve(String.format("page-%05d.csv", pageNo));

        log.info("taskId={} pageNo={} pageFile={}", ctx.getTaskId(), pageNo, pageFile.toAbsolutePath());

        if (Files.exists(pageFile)) {
            log.info("taskId={} pageNo={} already exists, skip", ctx.getTaskId(), pageNo);
            return; // æ³¨æ„ï¼šskip ä¸è¦ incrDonePagesï¼Œä¸è¦?updateProgress
        }

        if (pageDelayMs > 0) {
            try {
                Thread.sleep(pageDelayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // 1) æŸ¥è¯¢ DB
        long offset = (long) (pageNo - 1) * ctx.getPageSize();
        var rows = attendanceRecordMapper.selectPageByTimeRange(
                ctx.getStartTime(), ctx.getEndTime(),
                ctx.getPageSize(), offset
        );

        // 2) å†?CSV é¡µäº§ç‰?
        CsvWriterUtil.writePageCsvFromEntity(pageFile, rows, true);

        // 3) æ›´æ–°å†…å­˜ + DB
        boolean firstDone = ctx.markPageDoneOnce(pageNo);
        if (firstDone) {
            int done = ctx.incrDonePages();          // âœ?donePages +1
            ctx.updateLastDonePage(pageNo);          // âœ?max æ›´æ–°

            exportTaskMapper.updateProgress(
                    ctx.getTaskId(),
                    done,
                    ctx.getLastDonePageValue()       // âœ?ç”?max åŽçš„å€?
            );

            log.info("taskId={} pageNo={} PAGE_DONE done={}/{}",
                    ctx.getTaskId(), pageNo, done, ctx.getTotalPages());
        } else {
            // è¿™ç§æƒ…å†µç†è®ºä¸Šä¸åº”è¯¥å‘ç”Ÿï¼ˆé˜Ÿåˆ—ä¸­ä¸åº”é‡å¤é¡µï¼‰ï¼Œä½†å¹¶å‘/é‡å¤ start æ—¶ä¼šå‘ç”Ÿ
            log.warn("taskId={} pageNo={} duplicated PAGE_DONE ignored", ctx.getTaskId(), pageNo);
        }

        // 4) Redis Hash + Pub/Sub ä¸ŠæŠ¥
        ExportTaskEntity task = exportTaskMapper.selectById(ctx.getTaskId());
        progressReporter.updateMeta(task);

        ExportProgressMessage msg = new ExportProgressMessage();
        msg.setTaskId(ctx.getTaskId());
        msg.setStatus(task.getStatus().name());
        msg.setDonePages(task.getDonePages());
        msg.setTotalPages(task.getTotalPages());
        msg.setLastDonePage(task.getLastDonePage());
        msg.setPhase("PAGE_DONE");
        progressReporter.publishProgress(msg);
    }

}
