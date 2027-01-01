package com.lnjecit.knowledge.assistant.training.controller;

import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.common.error.CommonErrorCode;
import com.lnjecit.knowledge.assistant.common.error.ErrorCode;
import com.lnjecit.knowledge.assistant.training.service.TrainingAdmission;
import java.util.NoSuchElementException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// 训练业务拒绝应先于全局异常兜底处理，避免前端将明确拒绝当作提交结果未知。
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = TrainingTaskController.class)
public class TrainingApiErrors {
    private record Error(Integer getCode, String getMessage) implements ErrorCode {}

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Result<Void>> missing() {
        return ResponseEntity.status(404).body(Result.failure(CommonErrorCode.NOT_FOUND));
    }

    @ExceptionHandler(TrainingAdmission.Rejected.class)
    public ResponseEntity<Result<Void>> rejected(TrainingAdmission.Rejected failure) {
        Error error =
                switch (failure.reason()) {
                    case NOT_FOUND -> new Error(40400, "资源不存在");
                    case INVALID_INPUT, INVALID_PLAN -> new Error(40000, "训练输入或计划不合法");
                    case STALE_STATE -> new Error(40920, "训练状态已变化，请刷新");
                    case REQUEST_CONFLICT -> new Error(40921, "请求标识已用于其他操作");
                    case OWNER_BUSY, TASK_BUSY -> new Error(40922, "已有执行正在处理，请稍后重试");
                    case ASSESSMENT_LIMIT, BUDGET_EXCEEDED -> new Error(40923, "训练额度不足，请检查剩余额度");
                    case LOCAL_SOURCE_UNAVAILABLE -> new Error(40924, "当前资料不可访问");
                    case LOCAL_INSUFFICIENT_EVIDENCE -> new Error(40925, "当前资料不足");
                    case LOCAL_RETRIEVAL_FAILED, LOCAL_RETRIEVAL_TIMEOUT -> new Error(50320, "知识检索暂时不可用");
                    case MODEL_FAILED, MODEL_TIMEOUT, MODEL_RATE_LIMITED, MODEL_UNAVAILABLE -> new Error(
                            50321, "模型暂时不可用");
                    default -> new Error(40926, "当前状态不允许该操作，请刷新后重试");
                };
        return ResponseEntity.status(error.getCode() / 100).body(Result.failure(error));
    }
}
