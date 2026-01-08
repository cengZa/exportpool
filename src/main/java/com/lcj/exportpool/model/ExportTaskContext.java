package com.lcj.exportpool.model;

import lombok.Getter;
import lombok.Setter;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@Getter
@Setter
public class ExportTaskContext {

    private final Long taskId;
    private final int pageSize;
    private final int totalPages;
    private final Path tmpDir;

    // 查询条件（本例只用时间段）
    private final LocalDateTime startTime;
    private final LocalDateTime endTime;

    private final BlockingQueue<Integer> pageQueue;
    private final CountDownLatch latch;
    private final AtomicBoolean pauseFlag = new AtomicBoolean(false);
    private final AtomicBoolean stopFlag  = new AtomicBoolean(false);

    private final AtomicInteger donePages = new AtomicInteger(0);
    private final AtomicInteger lastDonePage = new AtomicInteger(0);

    private final AtomicBoolean finalizerStarted = new AtomicBoolean(false);

    private final Set<Integer> donePageSet = ConcurrentHashMap.newKeySet();


    private volatile ExportStatus status = ExportStatus.INIT;

    // ====== 新任务用构造（1..totalPages 全部待处理） ======
    public ExportTaskContext(Long taskId,
                             int pageSize,
                             int totalPages,
                             Path tmpDir,
                             LocalDateTime startTime,
                             LocalDateTime endTime) {
        this(taskId, pageSize, totalPages, tmpDir, startTime, endTime,
                null, 0, 0);
    }

    // ====== 恢复任务用构造（传入完成页集合） ======
    public ExportTaskContext(Long taskId,
                             int pageSize,
                             int totalPages,
                             Path tmpDir,
                             LocalDateTime startTime,
                             LocalDateTime endTime,
                             Collection<Integer> finishedPages,
                             int donePagesFromDb,
                             int lastDonePageFromDb) {
        this.taskId = taskId;
        this.pageSize = pageSize;
        this.totalPages = totalPages;
        this.tmpDir = tmpDir;
        this.startTime = startTime;
        this.endTime = endTime;

        try {
            if (!Files.exists(tmpDir)) {
                Files.createDirectories(tmpDir);
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to create tmpDir: " + tmpDir, e);
        }

        this.pageQueue = new LinkedBlockingQueue<>();

        if (finishedPages == null || finishedPages.isEmpty()) {
            for (int p = 1; p <= totalPages; p++) pageQueue.offer(p);
            this.latch = new CountDownLatch(totalPages);
            this.donePages.set(0);
            this.lastDonePage.set(0);
        } else {
            // ✅ 关键：恢复时把已完成页塞进 donePageSet（保证“按页去重”正确）
            this.donePageSet.addAll(finishedPages);

            int remaining = 0;
            for (int p = 1; p <= totalPages; p++) {
                if (!this.donePageSet.contains(p)) {
                    pageQueue.offer(p);
                    remaining++;
                }
            }
            this.latch = new CountDownLatch(remaining);

            // donePages/lastDonePage 初始值：以 donePageSet 为准更稳
            this.donePages.set(Math.max(donePagesFromDb, this.donePageSet.size()));
            int maxPage = this.donePageSet.stream().mapToInt(Integer::intValue).max().orElse(0);
            this.lastDonePage.set(Math.max(lastDonePageFromDb, maxPage));
        }
    }

    public int incrLastDonePage(){
        return lastDonePage.incrementAndGet();
    }

    public int incrDonePages() {
        return donePages.incrementAndGet();
    }

    public void updateLastDonePage(int pageNo) {
        lastDonePage.updateAndGet(old -> Math.max(old, pageNo));
    }

    public int getLastDonePageValue() {
        return lastDonePage.get();
    }

    public boolean markFinalizerStarted() { return finalizerStarted.compareAndSet(false, true); }

    public boolean markPageDoneOnce(int pageNo) {
        return donePageSet.add(pageNo); // true=首次完成，false=重复
    }

    public int donePagesAccurate() {
        return donePageSet.size();
    }

}