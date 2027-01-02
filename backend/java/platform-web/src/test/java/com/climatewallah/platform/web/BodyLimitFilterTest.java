package com.climatewallah.platform.web;

import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.*;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class BodyLimitFilterTest {
    private final BodyLimitFilter filter=new BodyLimitFilter(10,20);

    private static MockHttpServletRequest request(String path,int size,boolean declared) {
        var request=new MockHttpServletRequest("POST",path) {
            @Override public long getContentLengthLong() { return declared ? size : -1; }
        };
        request.setContentType("application/json");
        request.setContent(new byte[size]);
        return request;
    }

    /** Bytes that the service could read, or -1 if the filter answered itself. */
    private int read(MockHttpServletRequest request,MockHttpServletResponse response) throws Exception {
        var seen=new int[]{-1};
        filter.doFilter(request,response,(passed,ignored) -> {
            try (ServletInputStream body=((HttpServletRequest)passed).getInputStream()) { seen[0]=body.readAllBytes().length; }
        });
        return seen[0];
    }

    @Test void declaredLengthDecidesBeforeAnythingIsRead() throws Exception {
        var response=new MockHttpServletResponse();
        assertEquals(10,read(request("/api/auth/login",10,true),response));
        assertEquals(-1,read(request("/api/auth/login",11,true),response));
        assertEquals(413,response.getStatus());
        assertTrue(response.getContentAsString().contains("\"detail\":\"The request is too large.\""));
        assertEquals(20,read(request("/api/client/projects",20,true),new MockHttpServletResponse()));
        assertEquals(-1,read(request("/api/client/projects",21,true),new MockHttpServletResponse()));
    }

    @Test void bodiesWithoutLengthAreCounted() throws Exception {
        assertEquals(10,read(request("/api/public/assessment",10,false),new MockHttpServletResponse()));
        var refused=assertThrows(ResponseStatusException.class,() -> read(request("/api/public/assessment",11,false),new MockHttpServletResponse()));
        assertEquals(413,refused.getStatusCode().value());
        // The JSON reader wraps the refusal. The visitor must still see its status.
        HttpInputMessage none=new org.springframework.http.server.ServletServerHttpRequest(new MockHttpServletRequest());
        var answer=new ApiErrors().handleException(new HttpMessageNotReadableException("read",new IllegalStateException(refused),none),
                new ServletWebRequest(new MockHttpServletRequest("POST","/api/public/assessment")));
        assertEquals(413,answer.getStatusCode().value());
    }

    @Test void uploadsKeepTheirOwnLimit() throws Exception {
        var upload=request("/api/workspace/profile/avatar",5000,true);
        upload.setContentType("multipart/form-data; boundary=x");
        assertEquals(5000,read(upload,new MockHttpServletResponse()));
    }

    @Test void nullCharacterIsRefused() throws Exception {
        var search=request("/api/public/projects",0,true);
        search.setQueryString("search=%00");
        var response=new MockHttpServletResponse();
        assertEquals(-1,read(search,response));
        assertEquals(400,response.getStatus());
    }
}
