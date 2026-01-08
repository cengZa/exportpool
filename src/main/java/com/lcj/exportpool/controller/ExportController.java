package com.lcj.exportpool.controller;


import com.lcj.exportpool.model.ExportProgressVO;
import com.lcj.exportpool.model.ExportTaskCreateRequest;
import com.lcj.exportpool.service.ExportService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;


import java.io.IOException;

import java.nio.file.Path;
import java.util.Optional;

@RestController
@RequestMapping("/api/export")
public class ExportController {

    private final ExportService exportService;

    public ExportController(ExportService exportService) {
        this.exportService = exportService;
    }

    /**
     * 创建并启动任务
     */
    @PostMapping("/start")
    public ResponseEntity<Long> start(@RequestBody ExportTaskCreateRequest req) {
        Long taskId = exportService.createAndStartTask(
                req.getStartTime(), req.getEndTime(),
                req.getPageSize(), req.getTmpDir());
        return ResponseEntity.ok(taskId);
    }

    @PostMapping("/{taskId}/pause")
    public ResponseEntity<Void> pause(@PathVariable Long taskId) {
        exportService.pause(taskId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{taskId}/resume")
    public ResponseEntity<Void> resume(@PathVariable Long taskId) {
        exportService.resume(taskId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{taskId}/stop")
    public ResponseEntity<Void> stop(@PathVariable Long taskId) {
        exportService.stop(taskId);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/{taskId}/progress")
    public ResponseEntity<ExportProgressVO> progress(@PathVariable Long taskId) {
        ExportProgressVO vo = exportService.getProgress(taskId);
        return ResponseEntity.ok(vo);
    }

    /**
     * 简单下载接口：
     * - 若 final.csv 已存在，直接返回
     * - 若不存在，可以选择阻塞等待合并（示例中给出两种写法）
     */
    @GetMapping("/{taskId}/download")
    public ResponseEntity<Resource> download(@PathVariable Long taskId) throws IOException, InterruptedException {
        // 写法1：如果已经存在，就返回；否则先 waitAndMerge 一次
        Optional<Path> opt = exportService.getFinalFileIfExists(taskId);
        Path finalFile;
        if (opt.isPresent()) {
            finalFile = opt.get();
        } else {
            finalFile = exportService.waitAndMerge(taskId);
        }

        FileSystemResource resource = new FileSystemResource(finalFile.toFile());
        String filename = "export-" + taskId + ".csv";

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"")
                .body(resource);
    }
}