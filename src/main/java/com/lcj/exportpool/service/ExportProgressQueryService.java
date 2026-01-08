package com.lcj.exportpool.service;

import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.mapper.ExportTaskMapper;
import com.lcj.exportpool.model.ExportProgressVO;
import com.lcj.exportpool.model.ExportStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class ExportProgressQueryService {

    private final StringRedisTemplate redisTemplate;
    private final ExportTaskMapper exportTaskMapper;

    private static final String META_KEY_PREFIX = "export:task:";
    private static final String META_KEY_SUFFIX = ":meta";

    public ExportProgressVO queryProgress(Long taskId) {
        // 1) Redis Hash 优先
        ExportProgressVO fromRedis = queryFromRedis(taskId);
        if (fromRedis != null) {
            return fromRedis;
        }

        // 2) fallback DB
        ExportTaskEntity task = exportTaskMapper.selectById(taskId);
        if (task == null) {
            throw new IllegalArgumentException("task not found: " + taskId);
        }

        return new ExportProgressVO(
                task.getId(),
                task.getStatus() == null ? ExportStatus.INIT : task.getStatus(),
                safeInt(task.getDonePages()),
                safeInt(task.getTotalPages()),
                safeInt(task.getLastDonePage())
        );
    }

    private ExportProgressVO queryFromRedis(Long taskId) {
        String key = META_KEY_PREFIX + taskId + META_KEY_SUFFIX;

        Map<Object, Object> map = redisTemplate.opsForHash().entries(key);
        if (map == null || map.isEmpty()) {
            return null;
        }

        ExportStatus status = parseStatus(str(map.get("status")));
        int donePages = parseInt(map.get("donePages"), 0);
        int totalPages = parseInt(map.get("totalPages"), 0);
        int lastDonePage = parseInt(map.get("lastDonePage"), 0);

        return new ExportProgressVO(taskId, status, donePages, totalPages, lastDonePage);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static int parseInt(Object o, int defaultVal) {
        if (o == null) return defaultVal;
        try {
            return Integer.parseInt(o.toString());
        } catch (Exception ignored) {
            return defaultVal;
        }
    }

    private static int safeInt(Integer v) {
        return v == null ? 0 : v;
    }

    private static ExportStatus parseStatus(String s) {
        if (s == null || s.isBlank()) return ExportStatus.INIT;
        try {
            return ExportStatus.valueOf(s);
        } catch (Exception ignored) {
            return ExportStatus.INIT;
        }
    }
}
