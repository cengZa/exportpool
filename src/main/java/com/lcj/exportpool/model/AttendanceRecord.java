package com.lcj.exportpool.model;


import java.time.LocalDate;

public record AttendanceRecord(
        long id,
        String username,
        LocalDate date,
        String status
) {}