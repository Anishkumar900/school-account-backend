package com.school.web;

import com.school.service.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Every error returns {"message": "...", "fields": {...}}. */
@RestControllerAdvice
public class Errors {
    private static final Logger log = LoggerFactory.getLogger(Errors.class);

    private static ResponseEntity<Map<String, Object>> reply(HttpStatus s, String message, Map<String, String> fields) {
        return ResponseEntity.status(s).body(Map.of("message", message, "fields", fields));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<?> api(ApiException e) { return reply(e.status, e.getMessage(), Map.of()); }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<?> invalid(MethodArgumentNotValidException e) {
        Map<String, String> fields = new LinkedHashMap<>();
        e.getBindingResult().getFieldErrors().forEach(f -> fields.put(f.getField(), f.getDefaultMessage()));
        String first = fields.entrySet().stream().findFirst()
                .map(x -> x.getKey() + ": " + x.getValue()).orElse("Invalid input");
        return reply(HttpStatus.BAD_REQUEST, first, fields);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> unreadable(Exception e) {
        return reply(HttpStatus.BAD_REQUEST, "Some value has the wrong format (check numbers and dates)", Map.of());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<?> duplicate(DataIntegrityViolationException e) {
        log.warn("Data conflict", e);
        return reply(HttpStatus.CONFLICT, "This record already exists or a value is too long", Map.of());
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<?> tooBig(Exception e) { return reply(HttpStatus.PAYLOAD_TOO_LARGE, "File must be 2 MB or smaller", Map.of()); }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> other(Exception e) {
        if (e instanceof ErrorResponse er) // 404, 405, 415 ... keep their status
            return reply(HttpStatus.valueOf(er.getStatusCode().value()), "Request not supported", Map.of());
        log.error("Unexpected error", e);
        return reply(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong on the server. Check the server log", Map.of());
    }
}
