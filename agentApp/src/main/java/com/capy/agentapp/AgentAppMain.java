package com.capy.agentapp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 面向 Capy 调试的独立模拟目标 JVM 主程序（Java 8 兼容）。
 * <p>
 * 模拟线程池任务波动、可控 CPU 热点、轻度锁竞争、可选死锁、周期性 Minor GC、
 * 堆对象变动、本地回环长连接和固定耗时的 HTTP 接口。
 */
public class AgentAppMain {

    private static final Object SHARED_LOCK = new Object();
    private static final Object DEADLOCK_LOCK_A = new Object();
    private static final Object DEADLOCK_LOCK_B = new Object();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(true);
    private static final CountDownLatch STOP_LATCH = new CountDownLatch(1);

    private static final int DEFAULT_PORT = 18080;
    private static final int DEFAULT_HTTP_PORT = 18081;
    private static final int MAX_CACHE_ENTRIES = 256;

    /**
     * 用于在堆直方图中展示自定义对象数量与占用变化的缓存条目。
     */
    public static final class MockCacheEntry {
        private final long id;
        private final String tag;
        private final byte[] payload;

        public MockCacheEntry(long id, String tag, int sizeBytes) {
            this.id = id;
            this.tag = tag;
            this.payload = new byte[sizeBytes];
        }

        public long getId() {
            return id;
        }

        public String getTag() {
            return tag;
        }

        public int getPayloadLength() {
            return payload.length;
        }
    }

    /**
     * 自定义命名线程工厂，便于在 jstack 和线程池视图中识别工作线程。
     */
    private static final class NamedThreadFactory implements ThreadFactory {
        private final String prefix;
        private final boolean daemon;
        private final AtomicInteger sequence = new AtomicInteger(1);

        private NamedThreadFactory(String prefix, boolean daemon) {
            this.prefix = prefix;
            this.daemon = daemon;
        }

        @Override
        public Thread newThread(Runnable r) {
            Thread thread = new Thread(r, prefix + sequence.getAndIncrement());
            thread.setDaemon(daemon);
            return thread;
        }
    }

    public static void main(String[] args) throws Exception {
        final int preferredPort = Integer.getInteger("agent.port", DEFAULT_PORT);
        final boolean enableDeadlock = Boolean.getBoolean("agent.deadlock");

        final ThreadPoolExecutor orderPool = new ThreadPoolExecutor(
                4, 8, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(64),
                new NamedThreadFactory("order-worker-", true),
                new ThreadPoolExecutor.CallerRunsPolicy());

        final ThreadPoolExecutor reportPool = new ThreadPoolExecutor(
                2, 4, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(32),
                new NamedThreadFactory("report-io-", true),
                new ThreadPoolExecutor.DiscardOldestPolicy());

        final List<Thread> workers = new ArrayList<Thread>();
        final List<Socket> clientSockets = new ArrayList<Socket>();
        final List<Socket> acceptedSockets = new ArrayList<Socket>();
        final ServerSocket[] serverHolder = new ServerSocket[1];
        final MockOrderDatabase database = new MockOrderDatabase();
        database.initialize();
        final HttpServer httpServer = createHttpServer(database);

        // 1. 线程池任务投递：保持适度活跃线程与队列波动
        Thread poolFeeder = new Thread(new Runnable() {
            @Override
            public void run() {
                final AtomicLong seq = new AtomicLong(1);
                while (RUNNING.get()) {
                    for (int i = 0; i < 3 && RUNNING.get(); i++) {
                        final long taskId = seq.getAndIncrement();
                        orderPool.execute(new Runnable() {
                            @Override
                            public void run() {
                                sleepQuietly(150L + (taskId % 151L));
                            }
                        });
                    }
                    reportPool.execute(new Runnable() {
                        @Override
                        public void run() {
                            sleepQuietly(180L);
                        }
                    });
                    sleepQuietly(200L);
                }
            }
        }, "pool-task-feeder");
        poolFeeder.setDaemon(true);
        workers.add(poolFeeder);

        // 2. 可控 CPU 热点线程：每轮约 25ms SHA-256 摘要计算 + 75ms 休眠
        Thread cpuHotWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                long round = 0L;
                while (RUNNING.get()) {
                    computeHotDigest(round++);
                    sleepQuietly(75L);
                }
            }
        }, "cpu-hot-worker");
        cpuHotWorker.setDaemon(true);
        workers.add(cpuHotWorker);

        // 3. 轻度锁竞争线程（无死锁）
        workers.add(createLockContender("lock-contender-1"));
        workers.add(createLockContender("lock-contender-2"));

        // 4. 可选真实死锁线程（通过 -Dagent.deadlock=true 开启）
        if (enableDeadlock) {
            workers.add(createDeadlockWorker("deadlock-worker-1", DEADLOCK_LOCK_A, DEADLOCK_LOCK_B));
            workers.add(createDeadlockWorker("deadlock-worker-2", DEADLOCK_LOCK_B, DEADLOCK_LOCK_A));
        }

        // 5. GC 分配与有限缓存滚动写入：触发周期性 Minor GC 并维持自定义对象变化
        Thread gcAllocWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                Deque<MockCacheEntry> cache = new ArrayDeque<MockCacheEntry>(MAX_CACHE_ENTRIES);
                long seq = 1L;
                while (RUNNING.get()) {
                    byte[] temp = new byte[1024 * 1024];
                    temp[0] = (byte) (seq & 0xFF);
                    temp[temp.length - 1] = temp[0];

                    if (cache.size() >= MAX_CACHE_ENTRIES) {
                        cache.pollFirst();
                    }
                    cache.addLast(new MockCacheEntry(seq, "item-" + (seq % 16), 2048));
                    seq++;
                    sleepQuietly(300L);
                }
            }
        }, "gc-alloc-worker");
        gcAllocWorker.setDaemon(true);
        workers.add(gcAllocWorker);

        // 6. 本地回环网络监听与 2 条 ESTABLISHED 长连接（受限环境下优雅降级）
        int boundPort = -1;
        String networkStatus;
        try {
            InetAddress loopback = InetAddress.getByName("127.0.0.1");
            ServerSocket ss = new ServerSocket();
            try {
                ss.bind(new InetSocketAddress(loopback, preferredPort));
            } catch (IOException preferredOccupied) {
                ss.close();
                ss = new ServerSocket();
                ss.bind(new InetSocketAddress(loopback, 0));
            }
            serverHolder[0] = ss;
            boundPort = ss.getLocalPort();

            final ServerSocket server = ss;
            Thread acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (RUNNING.get() && !server.isClosed()) {
                        try {
                            final Socket accepted = server.accept();
                            synchronized (acceptedSockets) {
                                acceptedSockets.add(accepted);
                            }
                            Thread reader = new Thread(new Runnable() {
                                @Override
                                public void run() {
                                    drainSocket(accepted);
                                }
                            }, "mock-net-server-reader");
                            reader.setDaemon(true);
                            reader.start();
                        } catch (IOException ignored) {
                            if (!RUNNING.get() || server.isClosed()) {
                                break;
                            }
                        }
                    }
                }
            }, "mock-net-acceptor");
            acceptThread.setDaemon(true);
            acceptThread.start();

            for (int i = 0; i < 2; i++) {
                final Socket client = new Socket();
                client.connect(new InetSocketAddress(loopback, boundPort), 2000);
                clientSockets.add(client);

                Thread heartbeat = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        byte[] ping = "PING\n".getBytes(StandardCharsets.UTF_8);
                        while (RUNNING.get() && !client.isClosed()) {
                            try {
                                OutputStream out = client.getOutputStream();
                                out.write(ping);
                                out.flush();
                            } catch (IOException ignored) {
                                break;
                            }
                            sleepQuietly(2000L);
                        }
                    }
                }, "mock-net-client-" + (i + 1));
                heartbeat.setDaemon(true);
                heartbeat.start();
            }
            networkStatus = "LISTENING 127.0.0.1:" + boundPort + " (ESTABLISHED=" + clientSockets.size() + ")";
        } catch (Throwable t) {
            networkStatus = "NETWORK_BIND_FAILED: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            System.err.println("[WARN] 本地端口绑定失败，已优雅降级继续运行: " + networkStatus);
        }

        // 注册关闭钩子，确保收到 SIGTERM 时优雅清理线程池与 Socket
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                RUNNING.set(false);
                if (httpServer != null) {
                    httpServer.stop(0);
                }
                orderPool.shutdownNow();
                reportPool.shutdownNow();
                closeQuietly(serverHolder[0]);
                for (Socket s : clientSockets) {
                    closeQuietly(s);
                }
                synchronized (acceptedSockets) {
                    for (Socket s : acceptedSockets) {
                        closeQuietly(s);
                    }
                }
                STOP_LATCH.countDown();
            }
        }, "agent-app-shutdown-hook"));

        for (Thread worker : workers) {
            worker.start();
        }
        if (httpServer != null) {
            httpServer.start();
        }

        String jvmName = ManagementFactory.getRuntimeMXBean().getName();
        String pid = jvmName.contains("@") ? jvmName.substring(0, jvmName.indexOf('@')) : jvmName;
        System.out.println("PID=" + pid);
        System.out.println("PORT=" + boundPort);
        System.out.println("HTTP_PORT=" + (httpServer == null ? -1 : httpServer.getAddress().getPort()));
        System.out.println("NETWORK=" + networkStatus);
        System.out.println("DEADLOCK=" + enableDeadlock);
        System.out.println("AGENT_APP_READY");
        System.out.flush();

        STOP_LATCH.await();
    }

    private static HttpServer createHttpServer(MockOrderDatabase database) {
        int port = Integer.getInteger("agent.http.port", DEFAULT_HTTP_PORT);
        try {
            HttpServer server;
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 16);
            } catch (IOException e) {
                if (port == 0) {
                    throw e;
                }
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
            }
            server.createContext("/api/fast", exchange -> handleHttp(exchange, "/api/fast", 10L, database::queryTotal));
            server.createContext("/api/slow", exchange -> handleHttp(exchange, "/api/slow", 150L, database::queryTotalByItem));
            return server;
        } catch (IOException e) {
            System.err.println("HTTP 监听启动失败：" + e.getMessage());
            return null;
        }
    }

    private interface OrderQuery {
        int execute() throws SQLException;
    }

    private static void handleHttp(HttpExchange exchange, String path, long delayMs, OrderQuery query) throws IOException {
        try {
            if (!path.equals(exchange.getRequestURI().getPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            sleepQuietly(delayMs);
            int total;
            try {
                total = query.execute();
            } catch (SQLException e) {
                System.err.println("订单查询失败：" + e.getMessage());
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            byte[] body = ("{\"status\":\"ok\",\"totalCents\":" + total + "}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } finally {
            exchange.close();
        }
    }

    private static Thread createLockContender(String name) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (RUNNING.get()) {
                    synchronized (SHARED_LOCK) {
                        sleepQuietly(350L);
                    }
                    sleepQuietly(80L);
                }
            }
        }, name);
        thread.setDaemon(true);
        return thread;
    }

    private static Thread createDeadlockWorker(String name, final Object firstLock, final Object secondLock) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                synchronized (firstLock) {
                    // 短暂等待，确保两个线程分别持有第一把锁后再互相请求第二把锁
                    sleepQuietly(200L);
                    synchronized (secondLock) {
                        sleepQuietly(100L);
                    }
                }
            }
        }, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void computeHotDigest(long seed) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] data = ("capy-hot-" + seed).getBytes(StandardCharsets.UTF_8);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(25L);
            while (RUNNING.get() && System.nanoTime() < deadline) {
                for (int i = 0; i < 64; i++) {
                    data = md.digest(data);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void drainSocket(Socket socket) {
        byte[] buf = new byte[256];
        try {
            InputStream in = socket.getInputStream();
            while (RUNNING.get() && in.read(buf) != -1) {
                // 持续消费客户端心跳数据
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(socket);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(ServerSocket serverSocket) {
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
