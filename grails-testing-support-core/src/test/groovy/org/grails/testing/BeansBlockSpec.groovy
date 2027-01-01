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
package org.grails.testing

import org.springframework.core.ResolvableType

import grails.testing.services.ServiceUnitTest
import spock.lang.Shared
import spock.lang.Specification

class GreetingHelper {
    String text = 'hello'
}

class GreetingService {
    GreetingHelper greetingHelper

    String greet() {
        greetingHelper.text
    }
}

class BeansBlockSpec extends Specification implements ServiceUnitTest<GreetingService> {

    def beans = {
        bean(GreetingHelper)
    }

    void "a spec's beans block registers its beans, with no annotation and no nested class written"() {
        expect: 'the service under test is wired with them'
        service.greet() == 'hello'

        and: 'they came from the class the block compiled to'
        configurationClasses*.name == ['org.grails.testing.BeansBlockSpec$BeansConfiguration']
    }
}

abstract class BeansBlockBaseSpec extends Specification implements GrailsUnitTest {

    def beans = {
        bean('inheritedGreeting', StringBuilder) {
            new StringBuilder('inherited')
        }

        bean('sharedGreeting', StringBuilder) {
            new StringBuilder('base')
        }
    }
}

class InheritedBeansBlockSpec extends BeansBlockBaseSpec {

    def beans = {
        bean('sharedGreeting', StringBuilder) {
            new StringBuilder('subclass')
        }
    }

    void "a base spec's beans block applies to the specs that extend it, and the subclass's wins a shared name"() {
        expect:
        applicationContext.getBean('inheritedGreeting').toString() == 'inherited'
        applicationContext.getBean('sharedGreeting').toString() == 'subclass'
    }
}

class ConstructedTypeBeansBlockSpec extends Specification implements GrailsUnitTest {

    def beans = {
        bean('greetingHelper') { new GreetingHelper(text: 'constructed') }

        bean('helpers') { GreetingHelper greetingHelper -> new ArrayList<GreetingHelper>([greetingHelper]) }
    }

    void "a bean that names no type is declared as the type its body constructs, type arguments included"() {
        expect:
        applicationContext.getBean(GreetingHelper).text == 'constructed'

        and:
        applicationContext.getBeanProvider(ResolvableType.forClassWithGenerics(ArrayList, GreetingHelper))
                .getObject()
                .is(applicationContext.getBean('helpers'))
        applicationContext.getBean('helpers')*.text == ['constructed']
    }
}

class ByNameGreeter {
    GreetingHelper greetingHelper
    def greetingSource
}

class AutowireByNameBeansBlockSpec extends Specification implements GrailsUnitTest {

    def beans = {
        bean(GreetingHelper)
        bean('greetingSource') { new StringBuilder('source') }

        bean(ByNameGreeter).autowireByName()
        bean('unwiredGreeter', ByNameGreeter)
    }

    void "a bean declared autowireByName() has its properties filled by name, as a service's are"() {
        given:
        ByNameGreeter greeter = applicationContext.getBean('byNameGreeter', ByNameGreeter)

        expect:
        greeter.greetingHelper.is(applicationContext.getBean('greetingHelper'))
        greeter.greetingSource.toString() == 'source'

        and: 'one declared without it is not'
        applicationContext.getBean('unwiredGreeter', ByNameGreeter).greetingHelper == null
    }
}

class UnrelatedClosureCallableBeansSpec extends Specification implements GrailsUnitTest {

    Closure lookup = { Class type -> type.name }
    def defLookup = { Class type -> type.name }
    Object objectLookup = { Class type -> type.simpleName }
    private def privateDefLookup = { Class type -> type.packageName }
    final def finalDefLookup = { Class type -> type.simpleName }
    @Shared
    Closure sharedLookup = { Class type -> type.simpleName }
    @Shared
    def sharedDefLookup = { Class type -> type.name }
    private Closure privateLookup = { Class type -> type.packageName }

    def beans = {
        sharedLookup(String)
        sharedDefLookup(String)
        privateLookup(String)
        privateDefLookup(String)
        finalDefLookup(String)
        objectLookup(String)
        defLookup(String)
        lookup(String)
    }

    void "an unrelated beans closure calling declared Closure fields and properties keeps its Spock initializer"() {
        expect:
        beans.call() == 'java.lang.String'
        configurationClasses.isEmpty()
    }
}

class UnrelatedDefClosureBeansSpec extends Specification implements GrailsUnitTest {

    def lookup = { Class type -> type.name }
    def beans = { lookup(String) }

    void "an unrelated beans closure calling an instance def closure keeps its Spock initializer"() {
        expect:
        beans.call() == 'java.lang.String'
        configurationClasses.isEmpty()
    }
}

class UnrelatedObjectClosureBeansSpec extends Specification implements GrailsUnitTest {

    Object lookup = { Class type -> type.name }
    def beans = { lookup(String) }

    void "an unrelated beans closure calling an instance Object closure keeps its Spock initializer"() {
        expect:
        beans.call() == 'java.lang.String'
        configurationClasses.isEmpty()
    }
}

class UnrelatedSharedDefClosureBeansSpec extends Specification implements GrailsUnitTest {

    @Shared
    def lookup = { Class type -> type.name }
    @Shared
    private def aLookup = { Class type -> type.simpleName }
    private final def aFinalLookup = { Class type -> type.packageName }
    def methodPointer = this.&formatType
    def beans = {
        aLookup(String)
        aFinalLookup(String)
        methodPointer(String)
        lookup(String)
    }

    String formatType(Class<?> type) {
        type.name
    }

    void "an unrelated beans closure calling untyped @Shared, final, a-prefixed, and method-pointer helpers keeps its Spock initializer"() {
        expect:
        beans.call() == 'java.lang.String'
        configurationClasses.isEmpty()
    }
}
