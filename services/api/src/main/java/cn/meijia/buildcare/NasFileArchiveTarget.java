package cn.meijia.buildcare;

import java.io.IOException;
import java.util.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 先重验/恢复既存对象和完整part，只有确实需要新源时才进入微盘EOF下载合同。 */
public final class NasFileArchiveTarget implements FileArchiveTarget {
    private static final String SOURCE_REQUIRED="NAS_ARCHIVE_SOURCE_REQUIRED";
    private final NasArchiveStore store;
    public NasFileArchiveTarget(NasArchiveStore store){this.store=Objects.requireNonNull(store);}
    @Override public Optional<NasArchiveStore.ArchiveReceipt> recover(FileArchiveCoordinator.ArchiveObject object)throws IOException{
        outsideTransaction();var spec=object.archiveSpec();
        try(var read=store.openVerified(spec)){return Optional.of(read.receipt());}
        catch(NasArchiveStore.ArchiveFailure ex){if(!Set.of("NAS_NOT_VERIFIED","NAS_HISTORY_READ_FAILED").contains(ex.code()))throw ex;}
        try{return Optional.of(store.archive(spec,()->{throw NasArchiveStore.failure(SOURCE_REQUIRED);}));}
        catch(NasArchiveStore.ArchiveFailure ex){if(SOURCE_REQUIRED.equals(ex.code()))return Optional.empty();throw ex;}
    }
    @Override public NasArchiveStore.ArchiveReceipt archive(FileArchiveCoordinator.ArchiveObject object,FileArchiveSources source)throws IOException{
        outsideTransaction();return source.read(object,body->store.archive(object.archiveSpec(),()->body));
    }
    private static void outsideTransaction(){if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("NAS IO不能位于数据库事务中");}
}
