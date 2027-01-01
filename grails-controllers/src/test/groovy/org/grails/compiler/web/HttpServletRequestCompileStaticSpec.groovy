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
package org.grails.compiler.web

import jakarta.servlet.http.HttpServletRequest

import org.codehaus.groovy.control.MultipleCompilationErrorsException
import org.springframework.web.context.request.RequestContextHolder
import spock.lang.Specification

import grails.util.GrailsWebMockUtil
import org.grails.web.servlet.mvc.GrailsWebRequest

class HttpServletRequestCompileStaticSpec extends Specification {

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'a @GrailsCompileStatic controller resolves and executes request.format and request.withFormat via grails-mimetypes ExtensionModule'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        GrailsWebRequest webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.currentRequest.contentType = 'application/json'

        when:
        Class<?> controllerClass = gcl.parseClass('''
            package org.grails.compiler.web.test

            import grails.artefact.Controller
            import grails.compiler.GrailsCompileStatic

            @GrailsCompileStatic
            class FormatProbeController implements Controller {

                String checkFormat() {
                    String fmt = request.format
                    fmt?.toUpperCase()
                }

                Object negotiate() {
                    request.withFormat {
                        html { 'html-body' }
                        json { 'json-body' }
                        '*' { 'default-body' }
                    }
                }
            }
        '''.stripIndent())
        Object controller = controllerClass.getDeclaredConstructor().newInstance()

        then:
        controllerClass.getMethod('checkFormat').invoke(controller) == 'JSON'
        controllerClass.getMethod('negotiate').invoke(controller) == 'json-body'
    }

    void 'plain @CompileStatic resolves request.format and request.withFormat through grails-mimetypes ExtensionModule'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)
        GrailsWebRequest webRequest = GrailsWebMockUtil.bindMockWebRequest()
        webRequest.currentRequest.contentType = 'application/json'

        when:
        Class<?> helperClass = gcl.parseClass('''
            package org.grails.compiler.web.test

            import groovy.transform.CompileStatic
            import jakarta.servlet.http.HttpServletRequest

            @CompileStatic
            class StaticRequestFormatHelper {

                String readFormat(HttpServletRequest request) {
                    String fmt = request.format
                    fmt
                }

                Object runWithFormat(HttpServletRequest request, Closure<?> body) {
                    request.withFormat(body)
                }
            }
        '''.stripIndent())
        Object helper = helperClass.getDeclaredConstructor().newInstance()

        then:
        helperClass.getMethod('readFormat', HttpServletRequest).invoke(helper, webRequest.currentRequest) == 'json'
        helperClass.getMethod('runWithFormat', HttpServletRequest, Closure).invoke(helper, webRequest.currentRequest, {
            json { 'ok-json' }
            '*' { 'ok-any' }
        }) == 'ok-json'
    }

    void 'a @GrailsCompileStatic controller still rejects unknown properties on request'() {
        given:
        GroovyClassLoader gcl = new GroovyClassLoader(getClass().classLoader)

        when:
        gcl.parseClass('''
            package org.grails.compiler.web.test

            import grails.artefact.Controller
            import grails.compiler.GrailsCompileStatic

            @GrailsCompileStatic
            class BadRequestPropController implements Controller {

                Object checkBadProp() {
                    request.nonExistentRequestProperty
                }
            }
        '''.stripIndent())

        then:
        thrown(MultipleCompilationErrorsException)
    }
}
