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

package org.grails.taglib

import groovy.transform.CompileStatic

import org.codehaus.groovy.runtime.InvokerInvocationException
import spock.lang.Specification

import grails.core.gsp.GrailsTagLibClass
import org.grails.core.gsp.DefaultGrailsTagLibClass
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.taglib.encoder.OutputEncodingStack

class TagLibraryMetaUtilsSpec extends Specification {

    TagLibraryLookup lookup = new TagLibraryLookup() {
        @Override
        protected void putTagLib(Map<String, Object> tags, String name, GrailsTagLibClass taglib) {
            tags.put(name, taglib.clazz.getDeclaredConstructor().newInstance())
        }
    }

    def setup() {
        lookup.registerTagLib(new DefaultGrailsTagLibClass(DispatchingTagLib))
    }

    def cleanup() {
        OutputContextLookupHelper.lookupOutputContext().currentOutputEncodingStack = null
    }

    void 'a #kind tag called with #shape receives the expected attributes and body'() {
        expect:
        dispatch(tag, arguments as Object[]) == expected

        where:
        kind      | tag          | shape                 | arguments                || expected
        'closure' | 'closureTag' | 'no arguments'        | []                       || 'attrs=[:] body='
        'closure' | 'closureTag' | 'attributes'          | [[a: 1]]                 || 'attrs=[a:1] body='
        'closure' | 'closureTag' | 'a closure body'      | [{ -> 'inner' }]         || 'attrs=[:] body=inner'
        'closure' | 'closureTag' | 'a text body'         | ['text']                 || 'attrs=[:] body=text'
        'closure' | 'closureTag' | 'a GString body'      | ["${1 + 1}"]             || 'attrs=[:] body=2'
        'closure' | 'closureTag' | 'a single value'      | [42]                     || 'attrs=[closureTag:42] body='
        'closure' | 'closureTag' | 'a single null'       | [null]                   || 'attrs=[closureTag:null] body='
        'closure' | 'closureTag' | 'attributes and body' | [[a: 1], { -> 'inner' }] || 'attrs=[a:1] body=inner'
        'closure' | 'closureTag' | 'attributes and text' | [[a: 1], 'text']         || 'attrs=[a:1] body=text'
        'closure' | 'closureTag' | 'attributes and null' | [[a: 1], null]           || 'attrs=[a:1] body='
        'method'  | 'methodTag'  | 'no arguments'        | []                       || 'method attrs=[:] body='
        'method'  | 'methodTag'  | 'attributes'          | [[a: 1]]                 || 'method attrs=[a:1] body='
        'method'  | 'methodTag'  | 'a text body'         | ['text']                 || 'method attrs=[:] body=text'
        'method'  | 'methodTag'  | 'a single value'      | [42]                     || 'method attrs=[methodTag:42] body='
        'method'  | 'methodTag'  | 'attributes and body' | [[a: 1], { -> 'inner' }] || 'method attrs=[a:1] body=inner'
        'method'  | 'attrsOnly'  | 'attributes'          | [[a: 1]]                 || 'attrsOnly [a:1]'
    }

    void 'a single argument that is not wrapped in an array is the only argument'() {
        expect:
        TagLibraryMetaUtils.methodMissingForTagLib(dispatcherMetaClass(), Object, lookup, 'g', 'closureTag', [a: 1], false) ==
                'attrs=[a:1] body='
    }

    void 'the output a tag writes is captured and returned'() {
        expect:
        dispatch('writingTag', [[value: 'written']] as Object[]).toString() == 'written'
    }

    void 'a tag can add to the attributes of a call made with #shape'() {
        expect:
        dispatch('mutatingTag', arguments as Object[]) == expected

        where:
        shape          | arguments || expected
        'no arguments' | []        || '[added:true]'
        'a text body'  | ['text']  || '[added:true]'
        'a value'      | [1]       || '[mutatingTag:1, added:true]'
    }

    void 'the attributes written by a tag are visible in the map the caller passed'() {
        given:
        Map<String, Object> attrs = [:]

        when:
        dispatch('mutatingTag', [attrs] as Object[])

        then:
        attrs == [added: true]
    }

    void 'each call with no attributes gets its own attribute map'() {
        expect:
        dispatch('countingTag', [] as Object[]) == 1
        dispatch('countingTag', [] as Object[]) == 1
    }

    void 'a helper overload that no tag call shape matches is invoked directly'() {
        expect:
        dispatch('methodTag', ['a', 'b'] as Object[]) == 'helper a b'
        dispatch('methodTag', ['a', 'b', 'c'] as Object[]) == 'helper a b c'
        dispatch('attrsOnly', ['x', 3] as Object[]) == 'xxx'
    }

    void 'a call to #name that matches nothing reports the missing method with the calling type'() {
        when:
        Throwable thrown = thrownBy(lookup, 'g', name, arguments as Object[])

        then:
        thrown instanceof MissingMethodException
        ((MissingMethodException) thrown).method == name
        ((MissingMethodException) thrown).type == TagLibraryMetaUtilsSpec
        ((MissingMethodException) thrown).arguments == arguments as Object[]

        where:
        name         | arguments
        'noSuchTag'  | [[a: 1]]
        'closureTag' | [1, 2, 3]
        'methodTag'  | [1, 2, 3, 4]
    }

    void 'a namespace dispatcher resolves tags and helpers'() {
        given:
        NamespacedTagDispatcher dispatcher = new NamespacedTagDispatcher('g', TagLibraryMetaUtilsSpec, null, lookup)

        expect:
        dispatcher.closureTag(a: 1) == 'attrs=[a:1] body='
        dispatcher.methodTag('y', 'z') == 'helper y z'
    }

    void 'a statically compiled caller receives the #expected.simpleName raised by #scenario'() {
        when:
        Throwable thrown = thrownBy(lookup, 'g', tag, arguments as Object[])

        then:
        thrown.getClass() == expected
        thrown.message == message

        where:
        scenario                              | tag              | arguments         || expected                 | message
        'a closure tag'                       | 'failingClosure' | [[kind: 'state']] || IllegalStateException    | 'state'
        'a closure tag throwing checked'      | 'failingClosure' | [[kind: 'io']]    || IOException              | 'io'
        'a closure tag throwing a wrapper'    | 'failingClosure' | [[kind: 'wrap']]  || IllegalArgumentException | 'wrapped'
        'a method tag'                        | 'failingMethod'  | [[kind: 'state']] || IllegalStateException    | 'state'
        'a method tag throwing a wrapper'     | 'failingMethod'  | [[kind: 'wrap']]  || IllegalArgumentException | 'wrapped'
        'a helper overload'                   | 'failingMethod'  | ['state', 1]      || IllegalStateException    | 'state'
        'a helper overload throwing checked'  | 'failingMethod'  | ['io', 1]         || IOException              | 'io'
        'a helper overload throwing a wrapper' | 'failingMethod' | ['wrap', 1]       || IllegalArgumentException | 'wrapped'
    }

    void 'registering on a metaclass makes later calls resolve there'() {
        given:
        ExpandoMetaClass metaClass = dispatcherMetaClass()

        when:
        Object first = TagLibraryMetaUtils.methodMissingForTagLib(
                metaClass, Object, lookup, 'g', 'closureTag', [[a: 1]] as Object[], true)

        then:
        first == 'attrs=[a:1] body='
        [[Map], [Closure], [], [Map, Closure], [Map, CharSequence]].every {
            metaClass.pickMethod('closureTag', it as Class[]) != null
        }
        metaClass.invokeMethod(new Object(), 'closureTag', [[b: 2], 'text'] as Object[]) == 'attrs=[b:2] body=text'
        metaClass.invokeMethod(new Object(), 'closureTag', [] as Object[]) == 'attrs=[:] body='
        metaClass.invokeMethod(new Object(), 'closureTag', [{ -> 'inner' }] as Object[]) == 'attrs=[:] body=inner'
    }

    void 'calling a helper overload with registration adds the tag method to the metaclass'() {
        given:
        ExpandoMetaClass metaClass = dispatcherMetaClass()

        when:
        Object first = TagLibraryMetaUtils.methodMissingForTagLib(
                metaClass, Object, lookup, 'g', 'attrsOnly', ['x', 2] as Object[], true)

        then:
        first == 'xx'
        metaClass.invokeMethod(new Object(), 'attrsOnly', [[a: 1]] as Object[]) == 'attrsOnly [a:1]'
    }

    private Object dispatch(String name, Object[] arguments) {
        TagLibraryMetaUtils.methodMissingForTagLib(
                dispatcherMetaClass(), TagLibraryMetaUtilsSpec, lookup, 'g', name, arguments, false)
    }

    private static ExpandoMetaClass dispatcherMetaClass() {
        ExpandoMetaClass metaClass = new ExpandoMetaClass(Object, false, true)
        metaClass.initialize()
        metaClass
    }

    /**
     * Calls from statically compiled code, as the framework does, so that no dynamic call site of the
     * specification unwraps the exception on the way out.
     */
    @CompileStatic
    private static Throwable thrownBy(TagLibraryLookup lookup, String namespace, String name, Object[] arguments) {
        try {
            TagLibraryMetaUtils.methodMissingForTagLib(GroovySystem.metaClassRegistry.getMetaClass(Object),
                    TagLibraryMetaUtilsSpec, lookup, namespace, name, arguments, false)
            return null
        }
        catch (Throwable thrown) {
            return thrown
        }
    }

    static class DispatchingTagLib {

        static returnObjectForTags = ['closureTag', 'methodTag', 'attrsOnly', 'mutatingTag', 'countingTag',
                                      'failingClosure', 'failingMethod']

        Closure closureTag = { attrs, body ->
            "attrs=${attrs.toMapString()} body=${body()}".toString()
        }

        Closure writingTag = { attrs ->
            OutputEncodingStack.currentStack().taglibWriter.print(attrs.value)
        }

        Closure mutatingTag = { attrs ->
            attrs.put('added', true)
            attrs.toMapString()
        }

        Closure countingTag = { attrs ->
            attrs.count = (attrs.count ?: 0) + 1
            attrs.count
        }

        Closure failingClosure = { attrs ->
            DispatchingTagLib.fail(attrs.kind as String)
        }

        Object methodTag(Map attrs, Closure body) {
            "method attrs=${attrs.toMapString()} body=${body()}".toString()
        }

        Object methodTag(String first, String second) {
            "helper ${first} ${second}".toString()
        }

        Object methodTag(String first, String second, String third) {
            "helper ${first} ${second} ${third}".toString()
        }

        Object attrsOnly(Map attrs) {
            "attrsOnly ${attrs.toMapString()}".toString()
        }

        Object attrsOnly(String value, int times) {
            value * times
        }

        Object failingMethod(Map attrs) {
            fail(attrs.kind as String)
        }

        Object failingMethod(String kind, Integer ignored) {
            fail(kind)
        }

        static Object fail(String kind) {
            switch (kind) {
                case 'io':
                    throw new IOException('io')
                case 'wrap':
                    throw new InvokerInvocationException(new IllegalArgumentException('wrapped'))
                default:
                    throw new IllegalStateException(kind)
            }
        }
    }
}
