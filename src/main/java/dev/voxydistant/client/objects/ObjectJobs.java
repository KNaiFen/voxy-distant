package dev.voxydistant.client.objects;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One client object worker; callers retain reservations and retry when its bounded queue is full. */
final class ObjectJobs {
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2), task -> {
        var thread = new Thread(task, "Voxy Distant objects"); thread.setDaemon(true); thread.setPriority(Thread.MIN_PRIORITY); return thread;
    });
    private ObjectJobs() {}
    /** Called only by the client owner. The worker drains the queue but never submits more jobs. */
    static <T> Future<T> submit(Callable<T> task) {
        return WORKER.getQueue().remainingCapacity() == 0 ? null : WORKER.submit(task);
    }
}
