package io.github.xiaoyi0424.hyperflow.adapters.shutdown;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GracefulShutdownTest {

    @Test
    void drainsInFlightRequestsAndRejectsNewOnes() {
        GracefulShutdown shutdown = new GracefulShutdown();
        assertTrue(shutdown.tryEnter());
        assertTrue(shutdown.tryEnter());
        assertEquals(2, shutdown.inFlight());

        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(80);
            } catch (InterruptedException ignored) {
            }
            shutdown.exit();
            shutdown.exit();
        });
        worker.start();

        assertTrue(shutdown.drain(1000), "在途请求归零应成功 drain");
        assertFalse(shutdown.accepting());
        assertFalse(shutdown.tryEnter(), "drain 后拒绝新请求");
        assertEquals(0, shutdown.inFlight());
    }

    @Test
    void drainTimesOutWhenRequestStuck() {
        GracefulShutdown shutdown = new GracefulShutdown();
        assertTrue(shutdown.tryEnter());
        assertFalse(shutdown.drain(30));
        shutdown.exit();
    }
}
