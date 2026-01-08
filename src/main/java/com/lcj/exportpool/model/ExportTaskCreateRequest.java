package com.lcj.exportpool.model;

import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Setter
@Getter
public class ExportTaskCreateRequest {

    private LocalDateTime startTime;
    private LocalDateTime endTime;

    private int pageSize = 1000;
    private String tmpDir = "tmp-export-spring";

}