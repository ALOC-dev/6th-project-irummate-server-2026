package com.irummate.global.exception;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import static org.assertj.core.api.Assertions.assertThat;

class GlobalExceptionControllerLoggingTest {
    @Test void validationLogOmitsRejectedValue() {
        var result = new BeanPropertyBindingResult(new Object(), "dto");
        result.addError(new FieldError("dto", "phoneNumber", "010-9999-8888", false, new String[]{"Pattern"}, null, "invalid format"));
        var ex = new MethodArgumentNotValidException((MethodParameter) null, result); Logger logger = (Logger) LoggerFactory.getLogger(GlobalExceptionController.class); ListAppender<ILoggingEvent> app = new ListAppender<>(); app.start(); logger.addAppender(app);
        try { assertThat(new GlobalExceptionController().handleValidationException(ex).getStatusCode().value()).isEqualTo(400); String msg = app.list.get(0).getFormattedMessage(); assertThat(msg).contains("phoneNumber").doesNotContain("010-9999-8888"); } finally { logger.detachAppender(app); }
    }
}
