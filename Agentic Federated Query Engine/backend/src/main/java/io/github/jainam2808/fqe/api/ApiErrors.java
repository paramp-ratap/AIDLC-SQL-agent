/* Learning walkthrough
 * Centralizes exception-to-HTTP mapping using Spring controller advice.
 * Stable error codes let the client distinguish invalid input, missing resources, conflicts and temporary service failures.
 */
package io.github.jainam2808.fqe.api;

import io.github.jainam2808.fqe.jobs.JobException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public final class ApiErrors {
    public record ErrorBody(String code, String message) {
    }

    @ExceptionHandler(JobException.class)
    ResponseEntity<ErrorBody> job(JobException exception) {
        int status = switch (exception.code()) {
            case NOT_FOUND -> 404;
            case QUEUE_FULL -> 429;
            case IDEMPOTENCY_CONFLICT, RESULT_NOT_READY -> 409;
            case SERVICE_UNAVAILABLE -> 503;
        };
        return ResponseEntity.status(status).body(new ErrorBody(exception.code().name(), exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorBody> invalid(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ErrorBody("INVALID_REQUEST", exception.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> malformed(Exception exception) {
        return ResponseEntity.badRequest().body(new ErrorBody("INVALID_REQUEST", "Malformed JSON or argument"));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ErrorBody> metadata(DataAccessException exception) {
        return ResponseEntity.status(503).body(new ErrorBody("SERVICE_UNAVAILABLE", "Metadata database temporarily unavailable"));
    }
}
