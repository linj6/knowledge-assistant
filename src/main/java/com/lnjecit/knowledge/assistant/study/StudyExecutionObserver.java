package com.lnjecit.knowledge.assistant.study;

import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Node;
import com.lnjecit.knowledge.assistant.study.model.StudyWorkflowResult.Stage;
import java.time.Duration;
import java.util.concurrent.CancellationException;

/** 工作流边界通知，持久化及执行控制由调用方负责。 */
public interface StudyExecutionObserver {
    default void started(Stage stage) {}

    default void completed(Node node) {}

    default void checkpoint() {}

    default Duration limitChatTimeout(Duration configured) {
        return configured;
    }

    final class Stopped extends CancellationException {
        public Stopped(String code) {
            super(code);
        }

        public String code() {
            return getMessage();
        }
    }
}
