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
package eventlisteners

import org.springframework.context.event.EventListener
import org.springframework.core.MethodIntrospector
import org.springframework.core.annotation.AnnotatedElementUtils

import spock.lang.Specification
import spock.lang.Unroll

import grails.util.MethodAnnotationCandidates

/**
 * Verifies that a class is a candidate exactly when a method declared in its hierarchy carries the annotation, one
 * meta-annotated with it, or a container of such annotations, and that a class Spring's search finds an annotated
 * method on is always one.
 */
class MethodAnnotationCandidatesSpec extends Specification {

    MethodAnnotationCandidates candidates = new MethodAnnotationCandidates(EventListener)

    @Unroll
    void '#type.simpleName is a candidate: #candidate'() {
        expect:
        candidates.isCandidateClass(type) == candidate

        and: 'Spring\'s search finds an annotated method only on a candidate'
        candidate || springFinds(type).empty

        where:
        type                      | candidate
        DirectListener            | true
        InterfaceListener         | true
        PingHandler               | true
        DefaultMethodListener     | true
        SuperclassListener        | true
        OverridingListener        | true
        TraitListener             | true
        ComposedListener          | true
        DeepComposedListener      | true
        TransactionalListener     | true
        RepeatedListener          | true
        BridgedListener           | true
        PingTypedListener         | true
        StaticListener            | true
        PrivateListener           | true
        ProductFactoryBean        | true
        QuietBean                 | false
        QuietController           | false
        Recording                 | false
        Object                    | false
        Thread                    | false
        String[]                  | false
        int                       | false
    }

    void 'a class whose methods name a missing class is a candidate, left to the search'() {
        expect:
        candidates.isCandidateClass(HidingClassLoader.listenerNamingMissingType())
    }

    void 'a container of repeated annotations is matched through its element, though Spring does not look into it'() {
        expect:
        candidates.isCandidateClass(OnlyRepeatedTwice)
        springFinds(OnlyRepeatedTwice).empty
    }

    void 'the classes of the JDK are read for an annotation of the JDK'() {
        given:
        MethodAnnotationCandidates deprecated = new MethodAnnotationCandidates(Deprecated)

        expect:
        deprecated.isCandidateClass(Thread)
        !deprecated.isCandidateClass(QuietBean)
        deprecated.annotationType == Deprecated
    }

    void 'the answer is the same when asked again, and for a class sharing interfaces with one asked before'() {
        expect:
        candidates.isCandidateClass(InterfaceListener)
        candidates.isCandidateClass(InterfaceListener)
        candidates.isCandidateClass(ProxiedInterfaceListener)
        !candidates.isCandidateClass(QuietBean)
        !candidates.isCandidateClass(QuietBean)
    }

    private static Set springFinds(Class<?> type) {
        MethodIntrospector.selectMethods(type, { method ->
            AnnotatedElementUtils.findMergedAnnotation(method, EventListener)
        } as MethodIntrospector.MetadataLookup<EventListener>).keySet()
    }
}

/** Declares only the container of the repeatable listener annotation. */
class OnlyRepeatedTwice {

    @OnPingRepeatable
    @OnPingRepeatable
    void twice(Ping ping) {
    }
}
