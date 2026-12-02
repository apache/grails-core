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
package grails.test.mixin

import org.jspecify.annotations.Nullable
import spock.lang.Specification

import grails.testing.web.UrlMappingsUnitTest
import grails.testing.web.controllers.ControllerUnitTest
import grails.testing.web.interceptor.InterceptorUnitTest

/**
 * The results of the web unit test traits that can be {@code null} are declared {@link Nullable}.
 */
class WebUnitTestNullableResultsSpec extends Specification {

    void '#methodName in #trait.simpleName declares a nullable result'() {
        given:
        final method = trait.getMethod(methodName, parameterTypes as Class[])

        expect: 'the annotation can be read, which fails if the trait was written with it twice (GROOVY-12434)'
        method.annotatedReturnType.getAnnotation(Nullable) != null

        where:
        trait               | methodName         | parameterTypes
        ControllerUnitTest  | 'getView'          | []
        UrlMappingsUnitTest | 'mapURI'           | [String]
        InterceptorUnitTest | 'withInterceptors' | [Map, Closure]
    }
}
