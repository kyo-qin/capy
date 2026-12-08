package com.capy.otelagent;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;

/** 由 Agent 注入引导类加载器，记录实际的线程池和工作线程。 */
public final class PoolRegistry {

    private static final int MAX_POOLS = 128;
    private static final List<PoolEntry> POOLS = new ArrayList<PoolEntry>();

    private PoolRegistry() {
    }

    public static synchronized void add(ThreadPoolExecutor pool) {
        if (entry(pool) == null && POOLS.size() < MAX_POOLS) {
            POOLS.add(new PoolEntry(pool));
        }
    }

    public static synchronized void addWorker(ThreadPoolExecutor pool, Thread worker) {
        add(pool);
        PoolEntry entry = entry(pool);
        if (entry != null) {
            entry.workers.removeIf(reference -> reference.get() == null);
            entry.workers.add(new WeakReference<Thread>(worker));
        }
    }

    public static synchronized void removeWorker(ThreadPoolExecutor pool, Thread worker) {
        PoolEntry entry = entry(pool);
        if (entry != null) {
            entry.workers.removeIf(reference -> reference.get() == null || reference.get() == worker);
        }
    }

    public static synchronized List<ThreadPoolExecutor> pools() {
        List<ThreadPoolExecutor> result = new ArrayList<ThreadPoolExecutor>();
        Iterator<PoolEntry> it = POOLS.iterator();
        while (it.hasNext()) {
            ThreadPoolExecutor pool = it.next().pool.get();
            if (pool == null || pool.isTerminated()) {
                it.remove();
            } else {
                result.add(pool);
            }
        }
        return result;
    }

    public static synchronized List<Thread> workers(ThreadPoolExecutor pool) {
        List<Thread> result = new ArrayList<Thread>();
        PoolEntry entry = entry(pool);
        if (entry != null) {
            for (WeakReference<Thread> reference : entry.workers) {
                Thread thread = reference.get();
                if (thread != null && thread.isAlive()) {
                    result.add(thread);
                }
            }
        }
        return result;
    }

    private static PoolEntry entry(ThreadPoolExecutor pool) {
        Iterator<PoolEntry> it = POOLS.iterator();
        while (it.hasNext()) {
            PoolEntry entry = it.next();
            ThreadPoolExecutor candidate = entry.pool.get();
            if (candidate == pool) {
                return entry;
            }
            if (candidate == null || candidate.isTerminated()) {
                it.remove();
            }
        }
        return null;
    }

    static final class PoolEntry {
        private final WeakReference<ThreadPoolExecutor> pool;
        private final List<WeakReference<Thread>> workers = new ArrayList<WeakReference<Thread>>();

        PoolEntry(ThreadPoolExecutor pool) {
            this.pool = new WeakReference<ThreadPoolExecutor>(pool);
        }
    }
}
