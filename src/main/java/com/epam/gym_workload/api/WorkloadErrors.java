package com.epam.gym_workload.api;

import com.epam.gym_workload.workload.ReportYearRequiredException;
import com.epam.gym_workload.workload.WorkloadConflictException;
import com.epam.gym_workload.workload.WorkloadNotFoundException;
import com.epam.gym_workload.workload.WorkloadNotReadyException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Comparator;
import java.util.List;

@RestControllerAdvice
public class WorkloadErrors {

    @ExceptionHandler({HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            ConstraintViolationException.class})
    ProblemDetail invalidRequest(Exception exception) {
        return problem(HttpStatus.BAD_REQUEST, "Check the workload request for missing or invalid fields.");
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidBody(MethodArgumentNotValidException exception) {
        return validation(exception.getBindingResult().getFieldErrors().stream()
                .map(error -> validationIssue(error.getField(), error))
                .toList());
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail invalidParameters(HandlerMethodValidationException exception) {
        if (exception.isForReturnValue()) {
            return problem(HttpStatus.INTERNAL_SERVER_ERROR, "The workload response could not be generated.");
        }
        return validation(exception.getParameterValidationResults().stream()
                .flatMap(parameter -> parameter.getResolvableErrors().stream()
                        .map(error -> validationIssue(parameter.getMethodParameter().getParameterName(), error)))
                .toList());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidParameterType(MethodArgumentTypeMismatchException exception) {
        return validation(List.of(new ValidationIssue(exception.getName(), "TypeMismatch",
                "Check the format of the request parameter.")));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail missingHeader(MissingRequestHeaderException exception) {
        return validation(List.of(new ValidationIssue(exception.getHeaderName(), "Required",
                "Provide the required request header.")));
    }

    @ExceptionHandler(ReportYearRequiredException.class)
    ProblemDetail yearRequired(ReportYearRequiredException exception) {
        return validation(List.of(new ValidationIssue("year", "RequiredWithMonth", exception.getMessage())));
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

    private static ValidationIssue validationIssue(String field, MessageSourceResolvable error) {
        if (error instanceof FieldError fieldError) {
            if (fieldError.isBindingFailure()) {
                return new ValidationIssue(fieldError.getField(), "TypeMismatch", "Check the format of this field.");
            }
            field = fieldError.getField();
        }
        String[] codes = error.getCodes();
        String code = codes == null || codes.length == 0 ? "Invalid" : codes[codes.length - 1];
        String message = error.getDefaultMessage();
        return new ValidationIssue(field, code, message != null ? message : "Check the value of this field.");
    }

    private static ProblemDetail validation(List<ValidationIssue> errors) {
        if (errors.isEmpty()) {
            return problem(HttpStatus.BAD_REQUEST, "Check the workload request for missing or invalid fields.");
        }
        var problem = problem(HttpStatus.BAD_REQUEST,
                errors.size() == 1 ? errors.getFirst().detail() : "Correct the listed fields and try again.");
        problem.setProperty("errors", errors.stream()
                .sorted(Comparator.comparing(ValidationIssue::field, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(ValidationIssue::code))
                .map(ValidationIssue::toError)
                .toList());
        return problem;
    }

    private record ValidationIssue(String field, String code, String detail) {
        ValidationError toError() {
            String requirement = switch (code) {
                case "NotBlank" -> "must contain a non-whitespace character.";
                case "NotNull" -> "must be present and non-null.";
                case "Positive" -> "must be greater than 0.";
                case "PositiveOrZero" -> "must be greater than or equal to 0.";
                case "Size" -> "length is outside the allowed bounds.";
                case "Min" -> "is below the allowed minimum.";
                case "Max" -> "exceeds the allowed maximum.";
                case "TypeMismatch" -> "could not be converted to its declared type.";
                case "Required" -> "is a required request header.";
                case "RequiredWithMonth" -> "is required when month is present.";
                default -> "failed validation.";
            };
            return new ValidationError(field, code, (field != null ? field : "Request field") + " " + requirement);
        }
    }

    private record ValidationError(String field, String code, String message) {
    }

    static ProblemDetail problem(HttpStatus status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("transactionId", WorkloadTransactionFilter.currentId());
        return problem;
    }
}
