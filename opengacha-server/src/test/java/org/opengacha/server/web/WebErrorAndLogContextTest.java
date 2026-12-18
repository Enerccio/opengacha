package org.opengacha.server.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.common.value.Amount;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

class WebErrorAndLogContextTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new DomainExceptionHandler())
            .addFilters(new RequestLogContextFilter())
            .build();

    @Test
    void notFoundBecomesA404Problem() throws Exception {
        mvc.perform(get("/fail/not-found").header("X-Request-Id", "req-1"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("urn:opengacha:error:not_found"))
                .andExpect(jsonPath("$.title").value("Not found"))
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Player not found: 42"))
                .andExpect(jsonPath("$.code").value("not_found"))
                .andExpect(jsonPath("$.entity").value("Player"))
                .andExpect(jsonPath("$.requestId").value("req-1"));
    }

    @Test
    void insufficientFundsBecomesA422ProblemWithTheNumbers() throws Exception {
        mvc.perform(get("/fail/funds"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("insufficient_funds"))
                .andExpect(jsonPath("$.currency").value("premium"))
                .andExpect(jsonPath("$.required").value(160))
                .andExpect(jsonPath("$.available").value(100));
    }

    @Test
    void otherErrorsMapToTheirStatus() throws Exception {
        mvc.perform(get("/fail/conflict"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflict"));
        mvc.perform(get("/fail/validation"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.field").value("count"));
        mvc.perform(get("/fail/forbidden"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));
    }

    @Test
    void requestIdIsAvailableDuringTheRequestAndEchoed() throws Exception {
        mvc.perform(get("/context").header("X-Request-Id", "trace-abc.123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Request-Id", "trace-abc.123"))
                .andExpect(content().string("trace-abc.123|" + PlayerId.of(new RegionId(1), 7)));
    }

    @Test
    void generatesARequestIdWhenNoneOrAnUnsafeOneIsSupplied() throws Exception {
        String generated = mvc.perform(get("/context"))
                .andReturn()
                .getResponse()
                .getHeader("X-Request-Id");
        assertThat(generated).matches("[0-9a-f-]{36}");

        String replaced = mvc.perform(get("/context").header("X-Request-Id", "bad id\twith spaces"))
                .andReturn()
                .getResponse()
                .getHeader("X-Request-Id");
        assertThat(replaced).matches("[0-9a-f-]{36}");

        String tooLong = mvc.perform(get("/context").header("X-Request-Id", "x".repeat(65)))
                .andReturn()
                .getResponse()
                .getHeader("X-Request-Id");
        assertThat(tooLong).matches("[0-9a-f-]{36}");
    }

    @Test
    void logContextIsClearedAfterTheRequestEvenWhenItFails() throws Exception {
        mvc.perform(get("/context")).andExpect(status().isOk());
        assertThat(MDC.get(RequestLogContext.REQUEST_ID)).isNull();
        assertThat(MDC.get(RequestLogContext.PLAYER_ID)).isNull();

        mvc.perform(get("/fail/not-found")).andExpect(status().isNotFound());
        assertThat(MDC.get(RequestLogContext.REQUEST_ID)).isNull();
    }

    @RestController
    static class FailingController {

        @GetMapping("/fail/{kind}")
        String fail(@PathVariable("kind") String kind) {
            throw new DomainException(
                    switch (kind) {
                        case "not-found" -> new DomainError.NotFound("Player", "42");
                        case "funds" ->
                            new DomainError.InsufficientFunds(
                                    new CurrencyId("premium"), new Amount(160), new Amount(100));
                        case "conflict" -> new DomainError.Conflict("Already done");
                        case "validation" -> new DomainError.Validation("count", "must be 1 or 10");
                        default -> new DomainError.Forbidden("Not yours");
                    });
        }

        @GetMapping("/context")
        String context() {
            RequestLogContext.player(PlayerId.of(new RegionId(1), 7));
            return RequestLogContext.requestId() + "|" + MDC.get(RequestLogContext.PLAYER_ID);
        }
    }
}
