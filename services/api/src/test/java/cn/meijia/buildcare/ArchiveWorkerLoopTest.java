package cn.meijia.buildcare;

import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class ArchiveWorkerLoopTest {
    static final class Time extends Clock {Instant now=Instant.parse("2026-12-07T18:00:00Z");public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return now;}}
    static class Work implements ArchiveWorkerLoop.Work {int compensations,pages,processes;List<String> cursors=new ArrayList<>();int selected;public void compensate(int n){compensations++;}public ArchiveWorkerLoop.Page reconcile(String c,int n){pages++;cursors.add(c);return new ArchiveWorkerLoop.Page(selected,selected==0?null:"page-"+pages);}public boolean processOne(){processes++;return false;}}
    static ArchiveWorkerSettings settings(int batch,int pages){var v=ArchiveWorkerSettingsTest.valid();v.put("NAS_ARCHIVE_BATCH",""+batch);v.put("NAS_ARCHIVE_RECONCILE_PAGES",""+pages);return ArchiveWorkerSettings.from(v,"Linux");}
    @Test void disabledHasNoWork(){Work w=new Work();new ArchiveWorkerLoop(w,ArchiveWorkerSettings.from(Map.of(),"Linux"),new Time()).tick();assertEquals(0,w.compensations+w.pages+w.processes);}
    @Test void compensationIsEveryFiveMinutes(){Work w=new Work();Time t=new Time();var loop=new ArchiveWorkerLoop(w,settings(3,2),t);loop.tick();t.now=t.now.plusSeconds(299);loop.tick();assertEquals(1,w.compensations);t.now=t.now.plusSeconds(1);loop.tick();assertEquals(2,w.compensations);assertEquals(0,w.pages);}
    @Test void reconciliationBeginsAtShanghaiThreeOnly(){Work w=new Work();Time t=new Time();t.now=Instant.parse("2026-12-07T18:59:59Z");var loop=new ArchiveWorkerLoop(w,settings(3,2),t);loop.tick();assertEquals(0,w.pages);t.now=t.now.plusSeconds(1);loop.tick();assertEquals(1,w.pages);loop.tick();assertEquals(1,w.pages);t.now=t.now.plus(Duration.ofDays(1));loop.tick();assertEquals(2,w.pages);}
    @Test void reconciliationRetainsCursorAndBoundsPages(){Work w=new Work();w.selected=3;Time t=new Time();t.now=Instant.parse("2026-12-07T20:00:00Z");var loop=new ArchiveWorkerLoop(w,settings(3,2),t);assertEquals(2,loop.tick().reconciledPages());assertEquals(2,loop.tick().reconciledPages());assertEquals(Arrays.asList(null,"page-1","page-2","page-3"),w.cursors);}
    @Test void processBatchIsBounded(){Work w=new Work(){public boolean processOne(){processes++;return true;}};var tick=new ArchiveWorkerLoop(w,settings(3,2),new Time()).tick();assertEquals(3,tick.processed());assertEquals(3,w.processes);}
    @Test void elapsedBudgetStopsFurtherCalls(){AtomicLong nanos=new AtomicLong();Work w=new Work(){public boolean processOne(){processes++;nanos.addAndGet(Duration.ofSeconds(240).toNanos());return true;}};var tick=new ArchiveWorkerLoop(w,settings(3,2),new Time(),nanos::get).tick();assertEquals(1,tick.processed());}
    @Test void failedCompensationDoesNotHotRetry(){Work w=new Work(){public void compensate(int n){super.compensate(n);throw new IllegalStateException("private-path-or-secret");}};var loop=new ArchiveWorkerLoop(w,settings(3,2),new Time());assertTrue(loop.tick().failed());assertFalse(loop.tick().failed());assertEquals(1,w.compensations);}
    @Test void invalidCursorFailsWithoutInfiniteLoop(){Work w=new Work(){public ArchiveWorkerLoop.Page reconcile(String c,int n){return new ArchiveWorkerLoop.Page(n,c);}};Time t=new Time();t.now=Instant.parse("2026-12-07T20:00:00Z");assertTrue(new ArchiveWorkerLoop(w,settings(3,2),t).tick().failed());}
    @Test void overlappingTickNeverStartsSecondWork()throws Exception{CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);Work w=new Work(){public void compensate(int n){entered.countDown();try{if(!release.await(3,TimeUnit.SECONDS))throw new IllegalStateException();}catch(InterruptedException e){Thread.currentThread().interrupt();}}};var loop=new ArchiveWorkerLoop(w,settings(3,2),new Time());ExecutorService pool=Executors.newSingleThreadExecutor();try{Future<?> first=pool.submit(loop::tick);assertTrue(entered.await(3,TimeUnit.SECONDS));assertTrue(loop.tick().busy());release.countDown();first.get(3,TimeUnit.SECONDS);}finally{release.countDown();pool.shutdownNow();}}
}
