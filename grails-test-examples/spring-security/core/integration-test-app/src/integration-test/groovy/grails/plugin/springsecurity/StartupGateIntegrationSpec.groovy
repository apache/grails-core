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
package grails.plugin.springsecurity

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

import com.test.StartupRequestProbe
import spock.lang.Specification

import org.springframework.beans.factory.annotation.Autowired

import grails.testing.mixin.integration.Integration

@Integration
class StartupGateIntegrationSpec extends Specification {

    @Autowired
    StartupRequestProbe startupRequestProbe

    void 'a request sent before the security filter chains are built is rejected'() {
        expect: 'the request the probe sent when the server started was not served unsecured'
        startupRequestProbe.status == 503
    }

    void 'requests are secured once the application has started'() {
        given:
        final request = HttpRequest.newBuilder(URI.create("http://localhost:${serverPort}${startupRequestProbe.path}")).build()

        when:
        final response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding())

        then: 'the anonymous request to a URL without a rule is redirected to the login page'
        response.statusCode() == 302
        response.headers().firstValue('Location').get().endsWith('/login/auth')
    }
}
