package com.payneteasy.dcagent.servlets;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

public class FetchUrlHeadersTest {

    @Test
    public void headers_of_the_upstream_connection_are_not_passed_on() {
        for (String name : new String[]{":status", "Connection", "transfer-encoding", "Keep-Alive"}) {
            assertThat(FetchUrlServlet.isConnectionHeader(name)).as(name).isTrue();
        }
        for (String name : new String[]{"content-length", "Content-Type", "content-encoding", "etag"}) {
            assertThat(FetchUrlServlet.isConnectionHeader(name)).as(name).isFalse();
        }
    }
}
