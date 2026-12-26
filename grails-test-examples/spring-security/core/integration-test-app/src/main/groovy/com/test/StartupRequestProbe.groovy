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
package com.test

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

import groovy.transform.CompileStatic

import org.springframework.boot.web.server.context.WebServerInitializedEvent
import org.springframework.context.ApplicationListener

/**
 * Sends a request as soon as the embedded server accepts connections, which is before
 * the security plugin builds its filter chains, and records the response status.
 */
@CompileStatic
class StartupRequestProbe implements ApplicationListener<WebServerInitializedEvent> {

    String path
    Integer status

    void onApplicationEvent(WebServerInitializedEvent event) {
        final uri = URI.create("http://localhost:${event.webServer.port}${path}")
        final request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build()
        try {
            status = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode()
        }
        catch (IOException ignored) {
            // leave the status unset, so the spec fails instead of the application start
        }
    }
}
