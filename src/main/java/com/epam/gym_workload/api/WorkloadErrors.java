package com.epam.gym_workload.api;

import com.epam.gym_workload.workload.WorkloadConflictException;
import com.epam.gym_workload.workload.WorkloadNotFoundException;
import com.epam.gym_workload.workload.WorkloadNotReadyException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class WorkloadErrors {

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            MethodArgumentTypeMismatchException.class, ConstraintViolationException.class})
    ProblemDetail invalidRequest(Exception exception) {
        return problem(HttpStatus.BAD_REQUEST, "Check the workload request for missing or invalid fields.");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalidArguments(IllegalArgumentException exception) {
        return problem(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(WorkloadConflictException.class)
    ProblemDetail conflict(WorkloadConflictException exception) {
        return problem(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(WorkloadNotFoundException.class)
    ProblemDetail notFound(WorkloadNotFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail unavailable(DataAccessException exception) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Workload data is temporarily unavailable. Try again shortly.");
    }

    @ExceptionHandler(WorkloadNotReadyException.class)
    ProblemDetail waitingForSnapshot() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Workload is waiting for the training schedule from CRM.");
    }

    static ProblemDetail problem(HttpStatus status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("transactionId", WorkloadTransactionFilter.currentId());
        return problem;
    }
}
