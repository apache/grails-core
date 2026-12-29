/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package hello;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Spring Boot application that uses SiteMesh's filter integration starts and renders its GSP
 * views: only {@code <g:applyLayout>} needs the view-resolver integration, and it says so.
 *
 * <p>The filter dispatches to a decorator by its URL, and the GSP layouts of this application have
 * none, so no default decorator is set here: the views are rendered through the filter, which
 * leaves them undecorated. The error page carries the message, so the failure can be told from any
 * other.</p>
 */
@SpringBootTest(classes = Application.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "sitemesh.integration=filter", "sitemesh.decorator.default=", "spring.web.error.include-message=always" })
class SiteMeshFilterIntegrationTest {

    @Value("${local.server.port}")
    int port;

    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager())
            .followRedirects(HttpClient.Redirect.ALWAYS)
            .build();

    @Test
    void aViewWithoutApplyLayoutIsRendered() throws Exception {
        // the results view applies no layout of its own; the person comes from the submitted form,
        // whose view is rendered on the way back if it is invalid, so the form is not requested first
        HttpRequest submit = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("name=Ada&age=36"))
                .build();

        HttpResponse<String> response = client.send(submit, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("Congratulations Ada!");
    }

    @Test
    void applyLayoutNamesTheIntegrationItNeeds() throws Exception {
        // the form view applies layouts/sample with <g:applyLayout>
        // asked for as a browser does, which Spring Boot answers with its error page and the message
        HttpRequest form = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/"))
                .header("Accept", "text/html")
                .GET()
                .build();

        HttpResponse<String> response = client.send(form, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).contains("sitemesh.integration=filter does not register them");
        assertThat(response.body()).doesNotContain("<form");
    }
}
