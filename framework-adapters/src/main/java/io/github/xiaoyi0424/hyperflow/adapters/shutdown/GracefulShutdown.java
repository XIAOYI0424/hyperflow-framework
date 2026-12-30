package io.github.xiaoyi0424.hyperflow.adapters.shutdown;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 优雅停机（连接 drain）：停止接收新请求后，等待在途请求归零再关闭，
 * 超时则强制结束，配合 K8s terminationGracePeriodSeconds 与探针。
 */
public final class GracefulShutdown {
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final AtomicInteger inFlight = new AtomicInteger();

    public boolean tryEnter() {
        if (!accepting.get()) {
            return false;
        }
        inFlight.incrementAndGet();
        if (!accepting.get()) {
            inFlight.decrementAndGet();
            return false;
        }
        return true;
    }

    public void exit() {
        inFlight.decrementAndGet();
    }

    public boolean drain(long timeoutMs) {
        if (!accepting.compareAndSet(true, false)) {
            return false;
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (inFlight.get() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return inFlight.get() == 0;
    }

    public int inFlight() {
        return inFlight.get();
    }

    public boolean accepting() {
        return accepting.get();
    }
}
