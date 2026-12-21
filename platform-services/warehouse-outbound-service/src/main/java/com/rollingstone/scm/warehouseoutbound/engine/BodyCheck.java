package com.rollingstone.scm.warehouseoutbound.engine;

import java.util.Set;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

/**
 * The same bean-validation rules for every caller: the REST API validates bodies with @Valid, the UI builds them from
 * form fields, so the services check them again here (a 400 VALIDATION_FAILED either way).
 */
@Component
public class BodyCheck {

    private final Validator validator;

    public BodyCheck(Validator validator) {
        this.validator = validator;
    }

    public <T> T valid(T body) {
        if (body == null) {
            return null;
        }
        Set<ConstraintViolation<T>> v = validator.validate(body);
        if (!v.isEmpty()) {
            throw new ConstraintViolationException(v);
        }
        return body;
    }
}
