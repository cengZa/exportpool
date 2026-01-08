package com.lcj.exportpool.entity;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class AttendanceRecordEntity {
    private Long id;
    private Long userId;
    private String userNo;
    private String userName;
    private Long deviceId;
    private Long campusId;
    private Long buildingId;
    private Integer direction;
    private LocalDateTime punchTime;
    private Integer result;


}