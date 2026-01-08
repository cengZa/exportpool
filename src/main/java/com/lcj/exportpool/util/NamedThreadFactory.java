package com.lcj.exportpool.util;

import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

public class NamedThreadFactory implements ThreadFactory {

    private final String prefix;
    private final ThreadFactory delegate = Executors.defaultThreadFactory();
    private int index = 0;

    public NamedThreadFactory(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public synchronized Thread newThread(Runnable r) {
        Thread t = delegate.newThread(r);
        t.setName(prefix + index++);
        return t;
    }
}