package com.kad.jet.logging;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RequestLoggingFilterTest {

    @Test
    void logsRequestIdStatusAndPathWithoutQueryThenClearsMdc() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(RequestLoggingFilter.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/example");
        request.setQueryString("token=must-not-be-logged");
        MockHttpServletResponse response = new MockHttpServletResponse();
        RequestLoggingFilter filter = new RequestLoggingFilter();
        String[] requestIdInChain = new String[1];
        FilterChain chain = (servletRequest, servletResponse) -> {
            requestIdInChain[0] = MDC.get("requestId");
            assertNotNull(requestIdInChain[0]);
            assertDoesNotThrow(() -> UUID.fromString(requestIdInChain[0]));
            MDC.put("userId", "user-123");
            ((MockHttpServletResponse) servletResponse).setStatus(202);
        };

        try {
            filter.doFilter(request, response, chain);
        } finally {
            logger.detachAppender(appender);
        }

        assertNull(MDC.get("requestId"));
        assertNull(MDC.get("userId"));
        assertEquals(1, appender.list.size());
        ILoggingEvent event = appender.list.get(0);
        assertEquals(requestIdInChain[0], event.getMDCPropertyMap().get("requestId"));
        assertTrue(event.getFormattedMessage().contains("method=GET"));
        assertTrue(event.getFormattedMessage().contains("path=/api/example"));
        assertTrue(event.getFormattedMessage().contains("status=202"));
        assertTrue(event.getFormattedMessage().contains("userId=user-123"));
        assertFalse(event.getFormattedMessage().contains("token="));
    }
}
