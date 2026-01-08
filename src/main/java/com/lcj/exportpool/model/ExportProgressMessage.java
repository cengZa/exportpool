package com.lcj.exportpool.model;

import lombok.Data;

@Data
public class ExportProgressMessage {
    private Long taskId;
    private String status;      // INIT/RUNNING/PAUSED/COMPLETED/FAILED
    private Integer donePages;
    private Integer totalPages;
    private Integer lastDonePage;
    private String phase;       // PAGE_DONE / RUNNING / PAUSED / FAILED / COMPLETED ...
    private Long ts;            // 时间戳

}