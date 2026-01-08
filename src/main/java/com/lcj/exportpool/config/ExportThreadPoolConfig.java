package com.lcj.exportpool.config;

import com.lcj.exportpool.util.NamedThreadFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration
public class ExportThreadPoolConfig {

    @Bean
    public ThreadPoolExecutor exportThreadPoolExecutor() {
        int cores = Runtime.getRuntime().availableProcessors();
        return new ThreadPoolExecutor(
                Math.max(4, cores),
                Math.max(8, cores * 2),
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(cores * 20),
                new NamedThreadFactory("export-worker-"),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }
}