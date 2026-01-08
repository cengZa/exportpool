package com.lcj.exportpool.entity;

import com.lcj.exportpool.model.ExportStatus;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class ExportTaskEntity {
    private Long id;
    private String bizType;
    private ExportStatus status;
    private Integer pageSize;
    private Long totalRows;
    private Integer totalPages;
    private Integer donePages;
    private Integer lastDonePage;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private String tmpDir;
    private String outputPath;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

}