package io.jobcopilot.resumeassistant.domain.user.exception;

/** Another process is going through the queues and holds messages nobody else can see meanwhile. */
public class QueueSweepBusyException extends RuntimeException {

    public QueueSweepBusyException(Throwable cause) {
        super("The queues are being swept by another process", cause);
    }
}
