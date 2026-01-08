package com.lcj.exportpool.model;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ExportProgressVO {

    private Long taskId;
    private ExportStatus status;
    private int donePages;
    private int totalPages;
    private int lastDonePage;

    public ExportProgressVO() {}

    public ExportProgressVO(Long taskId, ExportStatus status,
                            int donePages, int totalPages, int lastDonePage) {
        this.taskId = taskId;
        this.status = status;
        this.donePages = donePages;
        this.totalPages = totalPages;
        this.lastDonePage = lastDonePage;
    }

}