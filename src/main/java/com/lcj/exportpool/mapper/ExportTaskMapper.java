package com.lcj.exportpool.mapper;

import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.model.ExportStatus;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ExportTaskMapper {

    int insert(ExportTaskEntity task);

    ExportTaskEntity selectById(@Param("id") Long id);

    int updateProgress(@Param("id") Long id,
                       @Param("donePages") int donePages,
                       @Param("lastDonePage") int lastDonePage);

    int updateStatus(@Param("id") Long id,
                     @Param("status") ExportStatus status);

    int updateCompleted(@Param("id") Long id,
                        @Param("status") ExportStatus status,
                        @Param("outputPath") String outputPath);

}