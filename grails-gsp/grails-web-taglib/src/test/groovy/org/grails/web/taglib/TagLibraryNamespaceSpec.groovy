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

package org.grails.web.taglib

import groovy.transform.CompileStatic

import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.request.RequestContextHolder

import grails.artefact.TagLibrary
import grails.core.gsp.GrailsTagLibClass
import grails.gsp.TagLib
import org.grails.core.gsp.DefaultGrailsTagLibClass
import org.grails.taglib.TagLibraryLookup
import org.grails.web.servlet.mvc.GrailsWebRequest
import spock.lang.Specification

/**
 * The namespace a tag library resolves its unqualified tag calls in, which is read on every such
 * call.
 */
class TagLibraryNamespaceSpec extends Specification {

    void cleanup() {
        RequestContextHolder.resetRequestAttributes()
    }

    void 'the namespace of #tagLib.class.simpleName is #expected'() {
        expect:
        tagLib.taglibNamespace == expected

        and: 'on every call'
        tagLib.taglibNamespace == expected

        where:
        tagLib                           || expected
        new UntypedNamespaceTagLib()     || 'untyped'
        new TypedNamespaceTagLib()       || 'typed'
        new InheritedNamespaceTagLib()   || 'typed'
        new OverridingNamespaceTagLib()  || 'overriding'
        new InstanceNamespaceTagLib()    || 'instance'
        new DefaultNamespaceTagLib()     || 'g'
    }

    void 'an instance namespace is read from the instance each time'() {
        given:
        InstanceNamespaceTagLib tagLib = new InstanceNamespaceTagLib()
        InstanceNamespaceTagLib other = new InstanceNamespaceTagLib(namespace: 'other')

        expect:
        tagLib.taglibNamespace == 'instance'
        other.taglibNamespace == 'other'

        when:
        tagLib.namespace = 'changed'

        then:
        tagLib.taglibNamespace == 'changed'
    }

    void 'a namespace added to the metaclass of one instance applies to that instance'() {
        given:
        DefaultNamespaceTagLib tagLib = new DefaultNamespaceTagLib()
        ExpandoMetaClass metaClass = new ExpandoMetaClass(DefaultNamespaceTagLib, false, true)
        metaClass.getNamespace = { -> 'added' }
        metaClass.initialize()
        tagLib.metaClass = metaClass

        expect:
        tagLib.taglibNamespace == 'added'
        new DefaultNamespaceTagLib().taglibNamespace == 'g'
    }

    void 'an unqualified tag call resolves in the namespace of the calling tag library, then in g'() {
        given:
        bindWebRequest()
        TagLibraryLookup lookup = newLookup(UntypedNamespaceTagLib, DefaultNamespaceTagLib)
        UntypedNamespaceTagLib caller = new UntypedNamespaceTagLib(tagLibraryLookup: lookup)

        expect:
        caller.callOwnAndDefaultTags() == 'own default'
    }

    void 'an unqualified tag property resolves in the namespace of the calling tag library, then in g'() {
        given:
        bindWebRequest()
        TagLibraryLookup lookup = newLookup(UntypedNamespaceTagLib, DefaultNamespaceTagLib)
        UntypedNamespaceTagLib caller = new UntypedNamespaceTagLib(tagLibraryLookup: lookup)

        expect:
        caller.ownTagProperty() instanceof Closure
        caller.defaultTagProperty() instanceof Closure
    }

    void 'the getProperty override of #tagLib.class.simpleName supplies the namespace'() {
        given:
        bindWebRequest()
        tagLib.tagLibraryLookup = newLookup(BaseNamespaceTagLib, RedirectedNamespaceTagLib)

        expect:
        tagLib.taglibNamespace == 'redirected'

        and: 'unqualified tag calls and tag properties resolve there'
        tagLib.callWhereTag() == 'redirected'
        tagLib.whereTagProperty().call() == 'redirected'

        where:
        tagLib << [new RedirectingTagLib(), new InheritedRedirectingTagLib()]
    }

    void 'a getProperty added to the metaclass of one instance supplies the namespace of that instance'() {
        given:
        bindWebRequest()
        TagLibraryLookup lookup = newLookup(BaseNamespaceTagLib, RedirectedNamespaceTagLib)
        BaseCallerTagLib tagLib = new BaseCallerTagLib(tagLibraryLookup: lookup)
        ExpandoMetaClass metaClass = new ExpandoMetaClass(BaseCallerTagLib, false, true)
        metaClass.getProperty = { String name ->
            name == 'namespace' ? 'redirected' : BaseCallerTagLib.metaClass.getProperty(delegate, name)
        }
        metaClass.initialize()
        tagLib.metaClass = metaClass

        expect:
        tagLib.taglibNamespace == 'redirected'
        tagLib.callWhereTag() == 'redirected'
        new BaseCallerTagLib().taglibNamespace == 'base'
    }

    void 'a getProperty that takes #parameter, added to the metaclass of one instance, supplies the namespace'() {
        given:
        BaseCallerTagLib tagLib = new BaseCallerTagLib()
        ExpandoMetaClass metaClass = new ExpandoMetaClass(BaseCallerTagLib, false, true)
        metaClass.getProperty = getProperty
        metaClass.initialize()
        tagLib.metaClass = metaClass

        expect:
        namespaceOf(tagLib) == 'redirected'
        namespaceOf(new BaseCallerTagLib()) == 'base'

        where:
        parameter             | getProperty
        'an untyped name'     | { name -> name == 'namespace' ? 'redirected' : null }
        'an Object name'      | { Object name -> name == 'namespace' ? 'redirected' : null }
        'a CharSequence name' | { CharSequence name -> name == 'namespace' ? 'redirected' : null }
    }

    void 'a getProperty added to the metaclass of #type.simpleName is inherited and supplies the namespace'() {
        given:
        type.metaClass.getProperty = { String name -> name == 'namespace' ? 'redirected' : null }
        ChildCallerTagLib tagLib = new ChildCallerTagLib()
        ExpandoMetaClass metaClass = new ExpandoMetaClass(ChildCallerTagLib, false, true)
        metaClass.initialize()
        tagLib.metaClass = metaClass

        expect:
        namespaceOf(tagLib) == 'redirected'

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(type)
        GroovySystem.metaClassRegistry.removeMetaClass(ChildCallerTagLib)

        where:
        type << [ParentCallerTagLib, CallerMarker, Object]
    }

    void 'a mixed in getProperty supplies the namespace'() {
        given:
        MixedCallerTagLib.mixin(RedirectingMixin)

        expect:
        namespaceOf(new MixedCallerTagLib()) == 'redirected'

        cleanup:
        GroovySystem.metaClassRegistry.removeMetaClass(MixedCallerTagLib)
        GroovySystem.metaClassRegistry.removeMetaClass(RedirectingMixin)
    }

    void 'an ExpandoMetaClass that does not add a getProperty leaves the namespace alone'() {
        given:
        BaseCallerTagLib tagLib = new BaseCallerTagLib()
        ExpandoMetaClass metaClass = new ExpandoMetaClass(BaseCallerTagLib, false, true)
        metaClass.unrelated = { -> 'unrelated' }
        metaClass.initialize()
        tagLib.metaClass = metaClass

        expect:
        namespaceOf(tagLib) == 'base'
    }

    void 'a category supplies the namespace while it is active'() {
        given:
        BaseCallerTagLib tagLib = new BaseCallerTagLib()

        expect:
        namespaceOf(tagLib) == 'base'
        use(NamespaceCategory) { namespaceOf(tagLib) } == 'category'
        namespaceOf(tagLib) == 'base'
    }

    void 'the entry of a tag library that is a map takes precedence over a private getter'() {
        given:
        MapTagLib tagLib = new MapTagLib()
        tagLib.put('namespace', 'entry')

        expect:
        namespaceOf(tagLib) == 'entry'
    }

    void 'a metaclass that implements property access itself supplies the namespace'() {
        given:
        BaseCallerTagLib tagLib = new BaseCallerTagLib()
        tagLib.setMetaClass(new DelegatingMetaClass(tagLib.getMetaClass()) {

            @Override
            Object getProperty(Object object, String name) {
                name == 'namespace' ? 'redirected' : super.getProperty(object, name)
            }
        })

        expect:
        // read statically: a dynamic call on the instance would replace this hand-installed metaclass
        namespaceOf(tagLib) == 'redirected'
    }

    @CompileStatic
    private static String namespaceOf(TagLibrary tagLib) {
        tagLib.taglibNamespace
    }

    private static void bindWebRequest() {
        RequestContextHolder.requestAttributes = new GrailsWebRequest(
                new MockHttpServletRequest(), new MockHttpServletResponse(), new MockServletContext())
    }

    private static TagLibraryLookup newLookup(Class<?>... tagLibClasses) {
        TagLibraryLookup lookup = new TagLibraryLookup() {
            @Override
            protected void putTagLib(Map<String, Object> tags, String name, GrailsTagLibClass taglib) {
                tags.put(name, taglib.newInstance())
            }
        }
        for (Class<?> tagLibClass : tagLibClasses) {
            lookup.registerTagLib(new DefaultGrailsTagLibClass(tagLibClass))
        }
        lookup
    }
}

@TagLib
class UntypedNamespaceTagLib {

    static namespace = 'untyped'
    static returnObjectForTags = ['ownTag']

    Closure ownTag = { attrs -> 'own' }

    String callOwnAndDefaultTags() {
        "${ownTag()} ${defaultTag()}"
    }

    Object ownTagProperty() {
        propertyMissing('ownTag')
    }

    Object defaultTagProperty() {
        propertyMissing('defaultTag')
    }
}

@TagLib
class TypedNamespaceTagLib {

    static String namespace = 'typed'
}

class InheritedNamespaceTagLib extends TypedNamespaceTagLib {
}

class OverridingNamespaceTagLib extends TypedNamespaceTagLib {

    static String namespace = 'overriding'
}

@TagLib
class InstanceNamespaceTagLib {

    String namespace = 'instance'
}

@TagLib
class DefaultNamespaceTagLib {

    static returnObjectForTags = ['defaultTag']

    Closure defaultTag = { attrs -> 'default' }
}

@TagLib
class BaseNamespaceTagLib {

    static namespace = 'base'
    static returnObjectForTags = ['whereTag']

    Closure whereTag = { attrs -> 'base' }
}

@TagLib
class RedirectedNamespaceTagLib {

    static namespace = 'redirected'
    static returnObjectForTags = ['whereTag']

    Closure whereTag = { attrs -> 'redirected' }
}

@TagLib
class BaseCallerTagLib {

    String namespace = 'base'

    String callWhereTag() {
        "${whereTag()}"
    }
}

interface CallerMarker {
}

@TagLib
class ParentCallerTagLib {

    String namespace = 'base'
}

class ChildCallerTagLib extends ParentCallerTagLib implements CallerMarker {
}

@TagLib
class MixedCallerTagLib {

    String namespace = 'base'
}

class RedirectingMixin {

    Object getProperty(String name) {
        name == 'namespace' ? 'redirected' : null
    }
}

class NamespaceCategory {

    static String getNamespace(BaseCallerTagLib tagLib) {
        'category'
    }
}

@TagLib
class MapTagLib extends HashMap<String, Object> {

    private String getNamespace() {
        'getter'
    }
}

@TagLib
class RedirectingTagLib {

    String namespace = 'base'

    @Override
    Object getProperty(String name) {
        name == 'namespace' ? 'redirected' : getMetaClass().getProperty(this, name)
    }

    String callWhereTag() {
        "${whereTag()}"
    }

    Object whereTagProperty() {
        propertyMissing('whereTag')
    }
}

class InheritedRedirectingTagLib extends RedirectingTagLib {
}
