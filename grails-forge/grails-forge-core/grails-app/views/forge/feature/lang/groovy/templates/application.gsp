%{--
Licensed to the Apache Software Foundation (ASF) under one
or more contributor license agreements.  See the NOTICE file
distributed with this work for additional information
regarding copyright ownership.  The ASF licenses this file
to you under the Apache License, Version 2.0 (the
"License"); you may not use this file except in compliance
with the License.  You may obtain a copy of the License at

https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing,
software distributed under the License is distributed on an
"AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
KIND, either express or implied.  See the License for the
specific language governing permissions and limitations
under the License.
--}%
<%@ page trimLogicLines="true" expressionCodec="none" %>
<%@ page import="org.grails.forge.application.ApplicationType" %>
<%@ page import="org.grails.forge.application.Project" %>
<%@ page import="org.grails.forge.feature.Features" %>
<%@ model="ApplicationType applicationType" %>
<%@ model="Project project" %>
<%@ model="Features features" %>
package ${project.getPackageName()}

import groovy.transform.CompileStatic

<% if (features.contains('grails-micronaut')) { %>
import io.micronaut.spring.boot.starter.EnableMicronaut

<% } %>
<% if (features.contains('component-scan')) { %>
import org.springframework.context.annotation.ComponentScan
<% } %>
<% if (features.contains('spring-boot-starter-security')) { %>
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.crypto.factory.PasswordEncoderFactories
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.web.SecurityFilterChain
<% } %>
<% if (features.contains('component-scan') || features.contains('spring-boot-starter-security')) { %>

<% } %>
import grails.boot.GrailsApp
import grails.boot.config.GrailsAutoConfiguration
<% if (applicationType.equals(ApplicationType.PLUGIN) || applicationType.equals(ApplicationType.WEB_PLUGIN)) { %>
import grails.plugins.metadata.PluginSource
<% } %>

<% if (applicationType.equals(ApplicationType.PLUGIN) || applicationType.equals(ApplicationType.WEB_PLUGIN)) { %>
@PluginSource
<% } %>
@CompileStatic
<% if (features.contains('component-scan')) { %>
@ComponentScan
<% } %>
<% if (features.contains('grails-micronaut')) { %>
@EnableMicronaut
<% } %>
<% if (features.contains('spring-boot-starter-security')) { %>
@EnableWebSecurity
<% } %>
class Application extends GrailsAutoConfiguration {
    static void main(String[] args) {
        GrailsApp.run(Application, args)
    }
    <% if (features.contains('spring-boot-starter-security')) { %>

    def beans = {

        bean(PasswordEncoder) {
            PasswordEncoderFactories.createDelegatingPasswordEncoder()
        }

        bean('filterChain', SecurityFilterChain) { HttpSecurity http ->
            http
                .authorizeHttpRequests {
                    it.requestMatchers('/', '/index', '/index.gsp', '/error', '/favicon.ico', '/assets/**').permitAll()
                      .requestMatchers('/user/**').hasRole('ADMIN')
                      .anyRequest().authenticated()
                }
                .formLogin { }
                .logout { it.logoutSuccessUrl('/') }
            http.build()
        }
    }
    <% } %>
}
