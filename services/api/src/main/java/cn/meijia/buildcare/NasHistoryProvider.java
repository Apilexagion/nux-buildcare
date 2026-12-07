package cn.meijia.buildcare;

import java.io.IOException;

/** Explicit history-only dependency; absence never enables or starts the archive worker. */
@FunctionalInterface
public interface NasHistoryProvider {
    default boolean configured(){return true;}
    NasArchiveStore.VerifiedRead open(NasArchiveStore.ArchiveSpec spec,String manifestKey,String manifestSha256)throws IOException;
    static NasHistoryProvider from(NasArchiveStore store){return store::openVerified;}
}
