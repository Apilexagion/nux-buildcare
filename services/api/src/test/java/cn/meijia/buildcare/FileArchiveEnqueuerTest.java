package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;

class FileArchiveEnqueuerTest {
    @Test void disabledNeverCallsCoordinator(){var coordinator=mock(FileArchiveCoordinator.class);assertFalse(new FileArchiveEnqueuer(false,coordinator).enqueue("untrusted"));verifyNoInteractions(coordinator);}
    @Test void committedTransferSurvivesEnqueueFailure(){var coordinator=mock(FileArchiveCoordinator.class);when(coordinator.enqueue("file")).thenThrow(new IllegalStateException("fixture-private-path"));assertFalse(new FileArchiveEnqueuer(true,coordinator).enqueue("file"));verify(coordinator).enqueue("file");}
    @Test void enabledQueuesExactlyOnceWithoutStartingWork(){var coordinator=mock(FileArchiveCoordinator.class);assertTrue(new FileArchiveEnqueuer(true,coordinator).enqueue("file"));verify(coordinator).enqueue("file");verifyNoMoreInteractions(coordinator);}
}
