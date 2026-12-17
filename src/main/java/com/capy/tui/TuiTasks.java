package com.capy.tui;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 展示后台操作的生命周期，并在操作支持的边界请求取消。 */
public final class TuiTasks {

    public enum Status {
        QUEUED("- 排队中"), RUNNING("~ 运行中"), CANCELLING("~ 正在取消"),
        CANCELLED("- 已取消"), DONE("+ 已完成"), PARTIAL("! 部分完成"), FAILED("x 失败");

        private final String label;

        Status(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    public static final class Task {
        private final String name;
        private final String target;
        private final Runnable onCancel;
        private final long createdAt = System.currentTimeMillis();
        private Status status = Status.QUEUED;
        private boolean cancellable;
        private String detail = "";
        private long finishedAt;
        private Supplier<String> liveDetail;
        private boolean sessionLink;

        private Task(String name, String target, boolean cancellable, Runnable onCancel) {
            this.name = name;
            this.target = target;
            this.cancellable = cancellable;
            this.onCancel = onCancel;
        }

        public synchronized boolean isActive() {
            return status == Status.QUEUED || status == Status.RUNNING || status == Status.CANCELLING;
        }

        public synchronized boolean canCancel() {
            return status == Status.QUEUED || (status == Status.RUNNING && cancellable);
        }

        public synchronized boolean isCancellationRequested() {
            return status == Status.CANCELLING || status == Status.CANCELLED;
        }

        public boolean cancel() {
            synchronized (this) {
                if (!canCancel()) {
                    return false;
                }
                if (status == Status.QUEUED && onCancel == null) {
                    finish(Status.CANCELLED, "");
                } else {
                    status = Status.CANCELLING;
                }
                notifyAll();
            }
            if (onCancel != null) {
                onCancel.run();
            }
            return true;
        }

        public synchronized boolean beginCommit() {
            if (isCancellationRequested()) {
                return false;
            }
            cancellable = false;
            return true;
        }

        public synchronized boolean waitUntilNextStep(long millis) throws InterruptedException {
            long until = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(millis);
            while (!isCancellationRequested()) {
                long remaining = until - System.nanoTime();
                if (remaining <= 0) {
                    return true;
                }
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
            }
            return false;
        }

        private synchronized boolean start() {
            if (status == Status.CANCELLING && onCancel != null) {
                return true;
            }
            if (status != Status.QUEUED) {
                return false;
            }
            status = Status.RUNNING;
            return true;
        }

        public synchronized void progress(String value) {
            detail = value == null ? "" : value;
        }

        public synchronized void observe(Supplier<String> value) {
            liveDetail = value;
        }

        public synchronized void enableSessionLink() {
            sessionLink = true;
        }

        public synchronized boolean canOpenSession() {
            return sessionLink && isActive();
        }

        public synchronized void finish(Status result, String message) {
            if (!isActive()) {
                return;
            }
            status = isCancellationRequested() ? Status.CANCELLED : result;
            if (message != null && !message.isEmpty()) {
                progress(message);
            }
            liveDetail = null;
            finishedAt = System.currentTimeMillis();
        }

        public synchronized Status getStatus() {
            return status;
        }

        public synchronized String getDetail() {
            return liveDetail == null ? detail : liveDetail.get();
        }

        public synchronized String getSummary() {
            long end = finishedAt == 0 ? System.currentTimeMillis() : finishedAt;
            String scope = target.isEmpty() ? "" : "  " + target;
            return status.getLabel() + "  " + name + scope + "  " + Math.max(0, (end - createdAt) / 1000) + "s";
        }
    }

    private static final int RECENT_LIMIT = 40;
    private final List<Task> tasks = new ArrayList<Task>();

    public synchronized List<Task> snapshot() {
        return new ArrayList<Task>(tasks);
    }

    public synchronized boolean hasActive(String name, String target) {
        for (Task task : tasks) {
            if (task.name.equals(name) && task.target.equals(target) && task.isActive()) {
                return true;
            }
        }
        return false;
    }

    public synchronized Task primary() {
        for (Task task : tasks) {
            if (task.isActive()) {
                return task;
            }
        }
        return tasks.isEmpty() ? null : tasks.get(0);
    }

    public Task submit(Executor executor, String name, String target, boolean cancellable,
            Runnable onCancel, Consumer<Task> action) {
        Task task = new Task(name, target, cancellable, onCancel);
        synchronized (this) {
            tasks.add(0, task);
            int finished = 0;
            for (int i = 0; i < tasks.size(); i++) {
                if (!tasks.get(i).isActive() && ++finished > RECENT_LIMIT) {
                    tasks.remove(i--);
                }
            }
        }
        try {
            executor.execute(() -> {
                if (!task.start()) {
                    return;
                }
                try {
                    action.accept(task);
                    task.finish(Status.DONE, "");
                } catch (RuntimeException e) {
                    String message = e.getMessage();
                    task.finish(Status.FAILED, message == null ? e.getClass().getSimpleName() : message);
                }
            });
        } catch (RejectedExecutionException e) {
            task.finish(Status.FAILED, "执行器已关闭");
            throw e;
        }
        return task;
    }
}
