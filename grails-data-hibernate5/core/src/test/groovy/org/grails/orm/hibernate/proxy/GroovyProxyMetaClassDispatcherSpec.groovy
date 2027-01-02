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
package org.grails.orm.hibernate.proxy

import java.util.concurrent.Callable

import org.codehaus.groovy.runtime.InvokerHelper
import spock.lang.Specification

class GroovyProxyMetaClassDispatcherSpec extends Specification {

    void "answers the persistent class MetaClass while the proxy has no interceptor"() {
        given:
        def dispatcher = new GroovyProxyMetaClassDispatcher(String)

        when: "the intercepted getMetaClass() answers Hibernate's stub value (null) during construction"
        def metaClass = dispatcher.intercept({ null } as Callable)

        then: "the entity's MetaClass is used"
        metaClass != null
        metaClass.theClass == String
    }

    void "leaves the proxy's own answer untouched once the interceptor is assigned"() {
        given:
        def dispatcher = new GroovyProxyMetaClassDispatcher(String)
        def assigned = new Object()

        expect:
        dispatcher.intercept({ assigned } as Callable).is(assigned)
    }

    void "the answer for a generated proxy is the persistent class MetaClass while the proxy has none"() {
        when: "the stock proxy class answered Hibernate's stub value (null) during construction"
        MetaClass metaClass = GroovyProxyMetaClassDispatcher.metaClassOr(null, String)

        then: "the entity's MetaClass is used"
        metaClass.is(InvokerHelper.getMetaClass(String))
    }

    void "the answer for a generated proxy is the proxy's own once it has one"() {
        given:
        MetaClass assigned = InvokerHelper.getMetaClass(Integer)

        expect:
        GroovyProxyMetaClassDispatcher.metaClassOr(assigned, String).is(assigned)
    }
}
