package cn.meijia.buildcare;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;

/** 进程级故障隔离；不宣称中断内核NAS IO，未完成任务靠租约与manifest恢复。 */
final class ArchiveWorkerWatchdog implements AutoCloseable {
    private final AtomicLong active=new AtomicLong(Long.MIN_VALUE);private final long budget;private final LongSupplier clock;private final IntConsumer terminate;
    private final ScheduledThreadPoolExecutor scheduler;
    ArchiveWorkerWatchdog(Duration duration,LongSupplier clock,IntConsumer terminate,boolean schedule){
        this.budget=duration.toNanos();this.clock=clock;this.terminate=terminate;
        scheduler=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"buildcare-archive-watchdog");t.setDaemon(true);return t;});scheduler.setRemoveOnCancelPolicy(true);
        if(schedule)scheduler.scheduleWithFixedDelay(this::check,1,1,TimeUnit.SECONDS);
    }
    void begin(){if(!active.compareAndSet(Long.MIN_VALUE,clock.getAsLong()))throw new IllegalStateException("ARCHIVE_CYCLE_OVERLAP");}
    void end(){active.set(Long.MIN_VALUE);}
    void check(){long start=active.get();if(start!=Long.MIN_VALUE&&clock.getAsLong()-start>=budget&&active.compareAndSet(start,Long.MIN_VALUE))terminate.accept(124);}
    @Override public void close(){scheduler.shutdownNow();}
}
