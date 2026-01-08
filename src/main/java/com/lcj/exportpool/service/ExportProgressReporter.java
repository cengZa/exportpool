package com.lcj.exportpool.service;


import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lcj.exportpool.entity.ExportTaskEntity;
import com.lcj.exportpool.model.ExportProgressMessage;
import com.lcj.exportpool.model.ExportStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

@Component
@Slf4j
public class ExportProgressReporter {

    private static final String META_KEY_PREFIX = "export:task:";
    private static final String META_KEY_SUFFIX = ":meta";
    private static final String PROGRESS_CHANNEL = "export:task:progress";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public ExportProgressReporter(StringRedisTemplate redisTemplate,
                                  ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    private String buildMetaKey(Long taskId) {
        return META_KEY_PREFIX + taskId + META_KEY_SUFFIX;
    }

    /**
     * 将任务当前进度写入 Redis Hash（持久基线）
     */
    public void updateMeta(ExportTaskEntity taskEntity) {
        String key = buildMetaKey(taskEntity.getId());

        Map<String, String> hash = new HashMap<>();
        ExportStatus status = taskEntity.getStatus();
        hash.put("status", status == null ? "" : status.name());
        hash.put("donePages", String.valueOf(
                taskEntity.getDonePages() == null ? 0 : taskEntity.getDonePages()));
        hash.put("totalPages", String.valueOf(
                taskEntity.getTotalPages() == null ? 0 : taskEntity.getTotalPages()));
        hash.put("lastDonePage", String.valueOf(
                taskEntity.getLastDonePage() == null ? 0 : taskEntity.getLastDonePage()));
        hash.put("updatedAt", String.valueOf(Instant.now().toEpochMilli()));

        redisTemplate.opsForHash().putAll(key, hash);
    }

    public void publishStatusEvent(ExportTaskEntity task, String phase) {
        updateMeta(task);

        ExportProgressMessage msg = new ExportProgressMessage();
        msg.setTaskId(task.getId());
        msg.setStatus(task.getStatus() == null ? ExportStatus.INIT.name() : task.getStatus().name());
        msg.setDonePages(task.getDonePages() == null ? 0 : task.getDonePages());
        msg.setTotalPages(task.getTotalPages() == null ? 0 : task.getTotalPages());
        msg.setLastDonePage(task.getLastDonePage() == null ? 0 : task.getLastDonePage());
        msg.setPhase(phase);

        publishProgress(msg);
    }


    /**
     * 发布一条进度消息到 Pub/Sub 频道
     */
    public void publishProgress(ExportProgressMessage msg) {
        try {
            msg.setTs(Instant.now().toEpochMilli());
            String json = objectMapper.writeValueAsString(msg);
            redisTemplate.convertAndSend(PROGRESS_CHANNEL, json);
        } catch (JsonProcessingException e) {
            // 打个 warn 日志即可，不要让导出因为监控失败
            log.warn("publishProgress failed, taskId={}", msg.getTaskId(), e);
        }
    }
}