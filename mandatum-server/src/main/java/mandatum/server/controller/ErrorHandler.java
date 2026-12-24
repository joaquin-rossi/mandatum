package mandatum.server.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import jakarta.servlet.http.HttpServletResponse;

import mandatum.HistoryGoneException;
import mandatum.SymbolExistsException;
import mandatum.UnknownSymbolException;

@RestControllerAdvice
public class ErrorHandler {
    @ExceptionHandler(UnknownSymbolException.class)
    ProblemDetail notFound(UnknownSymbolException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(SymbolExistsException.class)
    ProblemDetail conflict(SymbolExistsException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    // Clears what was written of the answer
    @ExceptionHandler(HistoryGoneException.class)
    ProblemDetail gone(HistoryGoneException e, HttpServletResponse response) {
        response.reset();
        return ProblemDetail.forStatusAndDetail(HttpStatus.GONE, e.getMessage());
    }

    // The library signals invalid input (e.g. bad order values) with these
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    // The message is the field's name
    @ExceptionHandler(NullPointerException.class)
    ProblemDetail missing(NullPointerException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Missing " + e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail unavailable(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
}
