package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.domain.shared.service.FileStorageService;
import io.jobcopilot.resumeassistant.domain.user.repository.UserDataPurger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Permanent account purge")
class AccountPurgeServiceTest {

    private final UserDataPurger purger = mock(UserDataPurger.class);
    private final FileStorageService storage = mock(FileStorageService.class);
    private final AccountPurgeService service = new AccountPurgeService(purger, storage);
    private final UUID user = UUID.randomUUID();

    @Test
    @DisplayName("Removes the database rows and then every stored file of the user")
    void removesRowsAndFiles() {
        when(purger.purge(user)).thenReturn(List.of("resumes/a.pdf", "conversations/c/b.png"));

        service.purge(user);

        verify(purger).purge(user);
        verify(storage).delete("resumes/a.pdf");
        verify(storage).delete("conversations/c/b.png");
    }

    @Test
    @DisplayName("A file that cannot be deleted does not stop the remaining files")
    void failedFileDoesNotStopOthers() {
        when(purger.purge(user)).thenReturn(List.of("one", "two"));
        doThrow(new IllegalStateException("storage down")).when(storage).delete("one");

        service.purge(user);

        verify(storage).delete("two");
    }
}
