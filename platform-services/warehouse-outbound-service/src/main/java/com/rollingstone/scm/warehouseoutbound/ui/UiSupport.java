package com.rollingstone.scm.warehouseoutbound.ui;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import com.rollingstone.scm.warehouseoutbound.common.error.ApiException;
import com.rollingstone.scm.warehouseoutbound.common.security.Actor;
import com.rollingstone.scm.warehouseoutbound.common.security.CurrentActor;
import com.rollingstone.scm.warehouseoutbound.common.web.ApiExceptionHandler;
import com.rollingstone.scm.warehouseoutbound.common.web.CorrelationIdFilter;
import com.rollingstone.scm.warehouseoutbound.config.ScmOutboundProperties;

/** Model attributes every page needs, and the UI's error rendering (the REST API has its own ProblemDetail handler). */
@ControllerAdvice(basePackageClasses = UiSupport.class, assignableTypes = BasicErrorController.class)
public class UiSupport {

    private static final Logger log = LoggerFactory.getLogger(UiSupport.class);

    /** One-shot message shown after a redirect (post/redirect/get). */
    public record Flash(String kind, String message) {
        public static Flash success(String message) {
            return new Flash("success", message);
        }

        public static Flash error(String message) {
            return new Flash("danger", message);
        }
    }

    private final CurrentActor currentActor;
    private final ScmOutboundProperties properties;

    public UiSupport(CurrentActor currentActor, ScmOutboundProperties properties) {
        this.currentActor = currentActor;
        this.properties = properties;
    }

    @ModelAttribute
    void common(Model model, HttpServletRequest request) {
        model.addAttribute("currentPath", request.getRequestURI());
        model.addAttribute("ui", properties.ui());
        model.addAttribute("serviceName", properties.serviceName());
        model.addAttribute("environment", properties.environment());
        Actor actor = currentActor.get();
        if (actor.actorType() != Actor.ActorType.SYSTEM && actor.subject() != null) {
            model.addAttribute("actor", actor);
        }
    }

    /** Business errors on GET pages render the error page with the real status (404 for other tenants' data). */
    @ExceptionHandler(ApiException.class)
    String apiError(ApiException ex, Model model, HttpServletRequest request, HttpServletResponse response) {
        response.setStatus(ex.status().value());
        model.addAttribute("status", ex.status().value());
        model.addAttribute("errorCode", ex.errorCode());
        model.addAttribute("message", ex.getMessage());
        model.addAttribute("correlationId", CorrelationIdFilter.current());
        common(model, request);
        return "error";
    }

    @ExceptionHandler({org.springframework.dao.DataAccessException.class, jakarta.persistence.PersistenceException.class})
    String databaseError(RuntimeException ex, Model model, HttpServletRequest request, HttpServletResponse response) {
        ApiException known = ApiExceptionHandler.impossibleCharacters(ex) ? new ApiException.BadRequest("INVALID_CHARACTERS", ApiExceptionHandler.IMPOSSIBLE_CHARACTERS)
                : ApiExceptionHandler.conflict(ex);
        if (known == null) {
            throw ex; // the general error page, with the full error in the log
        }
        return apiError(known, model, request, response);
    }

    /** For POST handlers: turn a business error into a flash message and go back to the page. */
    public static String redirectWithError(RedirectAttributes redirect, ApiException ex, String target) {
        log.debug("UI command rejected: {} {}", ex.errorCode(), ex.getMessage());
        redirect.addFlashAttribute("flash", Flash.error(ex.getMessage() + " [" + ex.errorCode() + "]"));
        return "redirect:" + target;
    }
}
