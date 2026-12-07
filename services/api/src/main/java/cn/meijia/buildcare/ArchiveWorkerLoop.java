package cn.meijia.buildcare;

import java.time.*;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/** 单个worker串行执行；固定5分钟补扫、上海03:00起分页对账，页数/任务/时间均有界。 */
public final class ArchiveWorkerLoop {
    public interface Work {
        void compensate(int limit);
        Page reconcile(String cursor,int limit);
        boolean processOne();
    }
    public record Page(int selected,String nextCursor) {}
    public record Tick(boolean busy,int processed,int reconciledPages,boolean failed) {}
    private static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    private final Work work;private final ArchiveWorkerSettings settings;private final Clock clock;private final LongSupplier nanos;
    private final AtomicBoolean running=new AtomicBoolean();private Instant nextCompensation=Instant.MIN;private LocalDate completedDay,activeDay;private String cursor;
    public ArchiveWorkerLoop(Work work,ArchiveWorkerSettings settings,Clock clock){this(work,settings,clock,System::nanoTime);}
    ArchiveWorkerLoop(Work work,ArchiveWorkerSettings settings,Clock clock,LongSupplier nanos){this.work=Objects.requireNonNull(work);this.settings=Objects.requireNonNull(settings);this.clock=Objects.requireNonNull(clock);this.nanos=Objects.requireNonNull(nanos);}
    public static Work coordinator(FileArchiveCoordinator coordinator){return new Work(){public void compensate(int n){coordinator.compensate(n);}public Page reconcile(String c,int n){var r=coordinator.reconcilePage(c,n);return new Page(r.selected(),r.nextCursor());}public boolean processOne(){return !"IDLE".equals(coordinator.runOne().state());}};}
    public Tick tick(){
        if(!settings.enabled())return new Tick(false,0,0,false);
        if(!running.compareAndSet(false,true))return new Tick(true,0,0,false);
        int processed=0,pages=0;long start=nanos.getAsLong();
        try{
            Instant now=clock.instant();
            if(!now.isBefore(nextCompensation)){nextCompensation=now.plus(Duration.ofMinutes(5));work.compensate(settings.batchSize());}
            LocalDate today=now.atZone(ZONE).toLocalDate();
            if(activeDay==null&&!today.equals(completedDay)&&!now.isBefore(today.atTime(3,0).atZone(ZONE).toInstant())){activeDay=today;cursor=null;}
            while(activeDay!=null&&pages<settings.reconcilePages()&&within(start)){
                Page page=Objects.requireNonNull(work.reconcile(cursor,settings.batchSize()));pages++;
                if(page.selected()<0||page.selected()>settings.batchSize()||page.selected()>0&&page.nextCursor()==null||page.nextCursor()!=null&&page.nextCursor().equals(cursor))throw new IllegalStateException("ARCHIVE_CURSOR_INVALID");
                if(page.selected()<settings.batchSize()){completedDay=activeDay;activeDay=null;cursor=null;break;}cursor=page.nextCursor();
            }
            while(processed<settings.batchSize()&&within(start)&&work.processOne())processed++;
            return new Tick(false,processed,pages,false);
        }catch(RuntimeException ex){return new Tick(false,processed,pages,true);}finally{running.set(false);}
    }
    private boolean within(long start){return nanos.getAsLong()-start<settings.cycleBudget().toNanos();}
}
