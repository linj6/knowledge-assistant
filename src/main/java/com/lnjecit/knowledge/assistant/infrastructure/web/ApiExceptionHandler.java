package com.lnjecit.knowledge.assistant.infrastructure.web;

import com.lnjecit.knowledge.assistant.common.RequestIdContext;
import com.lnjecit.knowledge.assistant.common.api.Result;
import com.lnjecit.knowledge.assistant.common.error.*;
import com.lnjecit.knowledge.assistant.infrastructure.logging.FailureLog;
import com.lnjecit.knowledge.assistant.ingestion.git.GitErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        CommonErrorCode code =
                switch (status.value()) {
                    case 404 -> CommonErrorCode.NOT_FOUND;
                    case 405 -> CommonErrorCode.METHOD_NOT_ALLOWED;
                    case 415 -> CommonErrorCode.UNSUPPORTED_MEDIA_TYPE;
                    default -> status.is5xxServerError()
                            ? CommonErrorCode.INTERNAL_ERROR
                            : CommonErrorCode.INVALID_ARGUMENT;
                };
        if (status.is5xxServerError()) FailureLog.error(LOG, "API_HTTP_" + status.value(), ex);
        return new ResponseEntity<>(error(code), headers, status);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> unexpected(Exception ex) {
        FailureLog.error(LOG, "API_INTERNAL_ERROR", ex);
        return ResponseEntity.status(500).body(error(CommonErrorCode.INTERNAL_ERROR));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> business(BusinessException ex) {
        ErrorCode code = ex.getErrorCode();
        if (code == CommonErrorCode.INTERNAL_ERROR) FailureLog.error(LOG, "API_BUSINESS_INTERNAL_ERROR", ex);
        else LOG.warn("requestId={} code={}", RequestIdContext.current(), code.getCode());
        return ResponseEntity.status(statusFor(code)).body(error(code));
    }

    private HttpStatus statusFor(ErrorCode code) {
        if (code instanceof GitErrorCode) return HttpStatus.valueOf(code.getCode() / 100);
        // 公共码显式映射；其他领域自定义码默认 400。
        if (!(code instanceof CommonErrorCode commonCode)) return HttpStatus.BAD_REQUEST;
        return switch (commonCode) {
            case NOT_FOUND,
                    KNOWLEDGE_BASE_NOT_FOUND,
                    CONVERSATION_NOT_FOUND,
                    MEMORY_NOT_FOUND,
                    STUDY_TASK_NOT_FOUND,
                    STUDY_REPORT_NOT_FOUND,
                    STUDY_TRACE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case METHOD_NOT_ALLOWED -> HttpStatus.METHOD_NOT_ALLOWED;
            case UNSUPPORTED_MEDIA_TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case STUDY_SUBMISSION_UNAVAILABLE, STUDY_WEB_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
            case USERNAME_EXISTS,
                    TURN_ID_CONFLICT,
                    TURN_IN_PROGRESS,
                    MEMORY_DUPLICATE,
                    KNOWLEDGE_BASE_BUSY,
                    DOCUMENT_BUSY,
                    IMPORT_TASK_RETRY_CONFLICT,
                    IMPORT_VERSION_NOT_RECOVERABLE,
                    STUDY_TASK_ACTIVE,
                    STUDY_SUBMISSION_BUSY,
                    MEMORY_LIMIT_REACHED -> HttpStatus.CONFLICT;
            case INVALID_ARGUMENT -> HttpStatus.BAD_REQUEST;
        };
    }

    private Result<Void> error(ErrorCode code) {
        // 只从错误码定义读取安全消息，不读取异常消息。
        return Result.failure(code);
    }
}
