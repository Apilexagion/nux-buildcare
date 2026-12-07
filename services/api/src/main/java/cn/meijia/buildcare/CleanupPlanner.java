package cn.meijia.buildcare;

import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** 纯计算预演，不执行删除、不将数据库账本冒充平台实际容量。证据只接受可信内部provider。 */
public final class CleanupPlanner {
    public static final long CAPACITY=10_000_000_000L,WARNING=9_000_000_000L,MIN_BATCH=1_000_000_000L;
    public static final Duration FRESHNESS=Duration.ofMinutes(5);
    public record Gates(boolean p0Accepted,boolean nasOnline,boolean independentBackupRecoverable,
            boolean ownedSpaceOnly,boolean quotaReleaseVerified,Instant platformMeasuredAt,Long platformUsedBytes,long reservedBytes){}
    public record Candidate(String id,long storageVersion,long bytes,Instant uploadedAt,String state,
            Instant nasRecheckedAt,boolean independentCopyVerified,boolean activeLease,boolean retentionHold){}
    public record Plan(boolean executionEnabled,String status,boolean warning,long requiredBytes,long selectedBytes,
            List<String> fileIds,List<String> blockers,int rejectedCandidates){}
    private CleanupPlanner(){}
    public static Plan simulate(Gates gates,List<Candidate> input,long incomingBytes,Instant now){
        Objects.requireNonNull(gates);Objects.requireNonNull(input);Objects.requireNonNull(now);
        if(incomingBytes<0||incomingBytes>FileService.MAX_BYTES||gates.reservedBytes()<0)throw new IllegalArgumentException("CLEANUP_INPUT_INVALID");
        LinkedHashSet<String> blockers=new LinkedHashSet<>();
        if(!gates.p0Accepted())blockers.add("P0_REAL_ACCEPTANCE_REQUIRED");
        if(!gates.nasOnline())blockers.add("NAS_ONLINE_RECHECK_REQUIRED");
        if(!gates.independentBackupRecoverable())blockers.add("INDEPENDENT_RESTORE_REQUIRED");
        if(!gates.ownedSpaceOnly())blockers.add("OWNED_SPACE_SCOPE_REQUIRED");
        if(!gates.quotaReleaseVerified())blockers.add("PLATFORM_RELEASE_PROOF_REQUIRED");
        boolean measured=gates.platformUsedBytes()!=null&&gates.platformUsedBytes()>=0&&fresh(gates.platformMeasuredAt(),now);
        if(!measured)blockers.add("PLATFORM_USAGE_UNVERIFIED");
        long required=MIN_BATCH;boolean warning=false;
        if(measured){
            long projected=saturated(gates.platformUsedBytes(),gates.reservedBytes(),incomingBytes);
            warning=saturated(gates.platformUsedBytes(),gates.reservedBytes(),0)>=WARNING;
            // 达到10GB即触发；至少释放1GB，并给本次完整上传保留严格小于上限的空间。
            required=Math.max(MIN_BATCH,projected>=CAPACITY?projected-CAPACITY+1:MIN_BATCH);
        }
        List<Candidate> eligible=new ArrayList<>();Set<String> seen=new HashSet<>();int rejected=0;
        for(Candidate candidate:input){
            if(candidate==null||candidate.id()==null||!candidate.id().matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||!seen.add(candidate.id()))throw new IllegalArgumentException("CLEANUP_CANDIDATE_INVALID");
            if(candidate.storageVersion()!=1||candidate.bytes()<1||candidate.bytes()>FileService.MAX_BYTES||candidate.uploadedAt()==null||candidate.uploadedAt().isAfter(now)||candidate.state()==null||!Set.of("NAS_VERIFIED","CLEAN_ELIGIBLE").contains(candidate.state())||!fresh(candidate.nasRecheckedAt(),now)||!candidate.independentCopyVerified()||candidate.activeLease()||candidate.retentionHold()){rejected++;continue;}
            eligible.add(candidate);
        }
        eligible.sort(Comparator.comparing(Candidate::uploadedAt).thenComparing(Candidate::id));
        long bytes=0;List<String> selected=new ArrayList<>();
        for(Candidate candidate:eligible){selected.add(candidate.id());bytes=Math.addExact(bytes,candidate.bytes());if(bytes>=required)break;}
        if(bytes<required)blockers.add("INSUFFICIENT_COMPLETE_FILES");
        // 即使所有预演安全门通过，也不由此计算器授予删除权；执行器必须另有生产验收及逐文件在线证明。
        return new Plan(false,blockers.isEmpty()?"SIMULATION_READY":"BLOCKED",warning,required,bytes,List.copyOf(selected),List.copyOf(blockers),rejected);
    }
    private static boolean fresh(Instant at,Instant now){return at!=null&&!at.isAfter(now)&&!at.isBefore(now.minus(FRESHNESS));}
    private static long saturated(long first,long second,long third){try{return Math.addExact(Math.addExact(first,second),third);}catch(ArithmeticException overflow){return Long.MAX_VALUE;}}
}
