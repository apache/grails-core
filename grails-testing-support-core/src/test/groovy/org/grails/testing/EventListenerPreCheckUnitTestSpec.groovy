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

import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.event.EventListener
import org.springframework.context.event.EventListenerMethodProcessor

import spock.lang.Specification

import grails.boot.config.EventListenerBeanFilter

class UnitPing {
}

class UnitListener {

    int heard

    @EventListener
    void onUnitPing(UnitPing ping) {
        heard++
    }
}

class SecondUnitListener extends UnitListener {
}

/** Leaves out the listeners of {@link SecondUnitListener}. */
class SecondUnitListenerFilter implements EventListenerBeanFilter {

    @Override
    boolean include(String beanName, Class<?> beanClass, boolean included) {
        beanClass.is(SecondUnitListener) ? false : included
    }
}

/**
 * A unit test context whose configuration turns {@code grails.spring.eventListeners.preCheck} on looks for the
 * listeners as an application does: with the processor that checks the classes of the beans first, consulting the
 * filters the test declares.
 */
class EventListenerPreCheckUnitTestSpec extends Specification implements GrailsUnitTest {

    Closure doWithConfig() {
        { config -> config.'grails.spring.eventListeners.preCheck' = 'true' }
    }

    def beans = {
        bean('unitListener', UnitListener)
        bean('secondUnitListener', SecondUnitListener)
        bean('secondUnitListenerFilter', SecondUnitListenerFilter)
    }

    void 'the listeners are looked for with the pre-check, and the filters the test declares are asked'() {
        expect:
        applicationContext.getBean(AnnotationConfigUtils.EVENT_LISTENER_PROCESSOR_BEAN_NAME).getClass() != EventListenerMethodProcessor

        when:
        applicationContext.publishEvent(new UnitPing())

        then:
        applicationContext.getBean('unitListener', UnitListener).heard == 1
        applicationContext.getBean('secondUnitListener', UnitListener).heard == 0
    }
}

/**
 * A unit test context whose configuration does not turn the setting on keeps Spring's processor.
 */
class EventListenerWithoutPreCheckUnitTestSpec extends Specification implements GrailsUnitTest {

    def beans = {
        bean('unitListener', UnitListener)
        bean('secondUnitListener', SecondUnitListener)
        bean('secondUnitListenerFilter', SecondUnitListenerFilter)
    }

    void 'the listeners are looked for with Spring\'s processor, which asks no filter'() {
        expect:
        applicationContext.getBean(AnnotationConfigUtils.EVENT_LISTENER_PROCESSOR_BEAN_NAME).getClass() == EventListenerMethodProcessor

        when:
        applicationContext.publishEvent(new UnitPing())

        then:
        applicationContext.getBean('unitListener', UnitListener).heard == 1
        applicationContext.getBean('secondUnitListener', UnitListener).heard == 1
    }
}
