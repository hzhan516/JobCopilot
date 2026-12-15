package io.jobcopilot.resumeassistant.application.user;

import io.jobcopilot.resumeassistant.api.user.facade.WorkPermitFacade;
import io.jobcopilot.resumeassistant.domain.user.exception.AccountRestrictedException;
import io.jobcopilot.resumeassistant.domain.user.repository.AccountWorkRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
public class WorkPermitService implements WorkPermitFacade {

    private final AccountWorkRepository works;
    private final TransactionTemplate ownTransaction;

    public WorkPermitService(AccountWorkRepository works, PlatformTransactionManager transactionManager) {
        this.works = works;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // The lookup joins the caller's transaction so that it sees an entity that is not committed yet. The record
    // itself is committed at once: it has to be visible before the work leaves, and a refusal must not poison
    // the caller's transaction.
    @Override
    public Optional<String> begin(String userId, String resumeVersionId, String jobId, String conversationId) {
        return works.resolveOwner(userId, resumeVersionId, jobId, conversationId).flatMap(this::open);
    }

    private Optional<String> open(UUID owner) {
        String workId = UUID.randomUUID().toString();
        try {
            ownTransaction.executeWithoutResult(status -> works.openExecution(workId, owner));
            return Optional.of(workId);
        } catch (AccountRestrictedException refused) {
            log.info("Refused AI work for an account that is being purged: userId={}", owner);
            return Optional.empty();
        }
    }

    @Override
    public boolean isActive(String workId) {
        return works.isStillPermitted(workId);
    }

    @Override
    public void finish(String workId) {
        ownTransaction.executeWithoutResult(status -> works.close(workId));
    }
}
