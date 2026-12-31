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
import org.apache.commons.logging.Log
import org.apache.commons.logging.LogFactory
import org.codehaus.groovy.reflection.CachedMethod
import org.codehaus.groovy.runtime.ScriptBytecodeAdapter
import org.codehaus.groovy.runtime.metaclass.MethodSelectionException

import org.springframework.context.ApplicationContext

import grails.core.gsp.GrailsTagLibClass
import grails.util.GrailsClassUtils
import org.grails.taglib.encoder.OutputContextLookupHelper

/**
 * Installs tags onto metaclasses.
 *
 * <p>Tags are resolved through {@link TagLibraryLookup} and invoked through
 * {@link CompiledTagInvocation}, so nothing needs installing onto a metaclass to call a tag. What
 * remains here is the dynamic dispatch that a tag library registered at runtime still relies on,
 * reachable through {@code methodMissingForTagLib} with metaclass installation switched off.
 *
 * <p>The methods that install onto a metaclass are deprecated individually. This class is not,
 * because {@link #methodMissingForTagLib} is how a call into a namespace no compiled tag library
 * describes is still dispatched, and is used by the tag library invoker trait, the namespace
 * dispatcher and a compiled page alike.
 */
class TagLibraryMetaUtils {

    private static final Log LOG = LogFactory.getLog(TagLibraryMetaUtils)

    // used for testing (GroovyPageUnitTestMixin.mockTagLib) and "nonEnhancedTagLibClasses" in GroovyPagesGrailsPlugin
    private final static Object[] EMPTY_OBJECT_ARRAY = new Object[0]

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void enhanceTagLibMetaClass(final GrailsTagLibClass taglib, TagLibraryLookup gspTagLibraryLookup) {
        final MetaClass mc = taglib.getMetaClass()
        final String namespace = taglib.namespace ?: TagOutput.DEFAULT_NAMESPACE
        enhanceTagLibMetaClass(mc, gspTagLibraryLookup, namespace)
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void enhanceTagLibMetaClass(MetaClass mc, TagLibraryLookup gspTagLibraryLookup, String namespace) {
        registerTagMethodContextMetaProperties(mc)
        registerTagMetaMethods(mc, gspTagLibraryLookup, namespace)
        registerNamespaceMetaProperties(mc, gspTagLibraryLookup)
    }

    @CompileStatic
    static void registerTagMethodContextMetaProperties(MetaClass metaClass) {
        GroovyObject mc = (GroovyObject) metaClass
        if (!metaClass.hasProperty('attrs') && !doesMethodExist(metaClass, 'getAttrs', [] as Class[])) {
            mc.setProperty('getAttrs') { ->
                TagMethodContext.currentAttrs()
            }
        }
        if (!metaClass.hasProperty('body') && !doesMethodExist(metaClass, 'getBody', [] as Class[])) {
            mc.setProperty('getBody') { ->
                TagMethodContext.currentBody()
            }
        }
        if (!doesMethodExist(metaClass, 'body', [] as Class[])) {
            mc.setProperty('body') { ->
                Closure currentBody = (Closure) TagMethodContext.currentBody()
                currentBody.call()
            }
        }
        if (!doesMethodExist(metaClass, 'body', [Map] as Class[])) {
            mc.setProperty('body') { Map arguments ->
                Closure currentBody = (Closure) TagMethodContext.currentBody()
                currentBody.call(arguments)
            }
        }
        if (!doesMethodExist(metaClass, 'body', [Object] as Class[])) {
            mc.setProperty('body') { Object argument ->
                Closure currentBody = (Closure) TagMethodContext.currentBody()
                currentBody.call(argument)
            }
        }
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void registerNamespaceMetaProperties(MetaClass mc, TagLibraryLookup gspTagLibraryLookup) {
        for (String ns : gspTagLibraryLookup.getAvailableNamespaces()) {
            registerNamespaceMetaProperty(mc, gspTagLibraryLookup, ns)
        }
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void registerNamespaceMetaProperty(MetaClass metaClass, TagLibraryLookup gspTagLibraryLookup, String namespace) {
        if (!doesMethodExist(metaClass, GrailsClassUtils.getGetterName(namespace), [] as Class[], false, true)) {
            registerPropertyMissingForTag(metaClass, namespace, gspTagLibraryLookup.lookupNamespaceDispatcher(namespace))
        }
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static registerMethodMissingForTags(MetaClass metaClass, TagLibraryLookup gspTagLibraryLookup, String namespace, String name, boolean addAll = true, boolean overrideMethods = true) {
        GroovyObject mc = (GroovyObject) metaClass

        if (shouldRegisterTagDispatcher(metaClass, namespace, name, [Map, Closure] as Class[], overrideMethods)) {
            mc.setProperty(name) { Map attrs, Closure body ->
                captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, attrs, body)
            }
        }
        if (shouldRegisterTagDispatcher(metaClass, namespace, name, [Map, CharSequence] as Class[], overrideMethods)) {
            mc.setProperty(name) { Map attrs, CharSequence body ->
                captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, attrs, new TagOutput.ConstantClosure(body))
            }
        }
        if (shouldRegisterTagDispatcher(metaClass, namespace, name, [Map] as Class[], overrideMethods)) {
            mc.setProperty(name) { Map attrs ->
                captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, attrs, null)
            }
        }
        if (addAll) {
            if (shouldRegisterTagDispatcher(metaClass, namespace, name, [Closure] as Class[], overrideMethods)) {
                mc.setProperty(name) { Closure body ->
                    captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, [:], body)
                }
            }
            if (shouldRegisterTagDispatcher(metaClass, namespace, name, [] as Class[], overrideMethods)) {
                mc.setProperty(name) { ->
                    captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, [:], null)
                }
            }
        }
    }

    @CompileStatic
    private static boolean shouldRegisterTagDispatcher(MetaClass metaClass, String namespace, String name, Class[] parameterTypes, boolean overrideMethods) {
        boolean methodExists = doesMethodExist(metaClass, name, parameterTypes)
        if (!methodExists) {
            return true
        }
        if (overrideMethods) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Registering tag dispatcher ${namespace}:${name} over existing method ${metaClass.theClass.name}.${name}(${parameterTypes*.simpleName.join(', ')})")
            }
            return true
        }
        return false
    }

    @CompileStatic
    private static Object captureTagOutputForMethodCall(TagLibraryLookup gspTagLibraryLookup, String namespace, String name, Map attrs, Object body) {
        Object output = TagOutput.captureTagOutput(gspTagLibraryLookup, namespace, name, attrs, body, OutputContextLookupHelper.lookupOutputContext())
        return output
    }

    @Deprecated(since = '8.0.0')
    static registerMethodMissingForTags(MetaClass mc, ApplicationContext ctx,
                                        GrailsTagLibClass tagLibraryClass, String name) {
        TagLibraryLookup gspTagLibraryLookup = ctx.getBean('gspTagLibraryLookup')
        String namespace = tagLibraryClass.namespace ?: TagOutput.DEFAULT_NAMESPACE
        registerMethodMissingForTags(mc, gspTagLibraryLookup, namespace, name)
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void registerPropertyMissingForTag(MetaClass metaClass, String name, Object result) {
        GroovyObject mc = (GroovyObject) metaClass
        mc.setProperty(GrailsClassUtils.getGetterName(name)) { -> result }
    }

    @CompileStatic
    @Deprecated(since = '8.0.0')
    static void registerTagMetaMethods(MetaClass emc, TagLibraryLookup lookup, String namespace, boolean overrideMethods = true) {
        for (String tagName : lookup.getAvailableTags(namespace)) {
            boolean addAll = !(namespace == TagOutput.DEFAULT_NAMESPACE && tagName == 'hasErrors')
            registerMethodMissingForTags(emc, lookup, namespace, tagName, addAll, overrideMethods)
        }
        if (namespace != TagOutput.DEFAULT_NAMESPACE) {
            registerTagMetaMethods(emc, lookup, TagOutput.DEFAULT_NAMESPACE, false)
        }
    }

    @CompileStatic
    protected static boolean doesMethodExist(final MetaClass mc, final String methodName, final Class[] parameterTypes, boolean staticScope = false, boolean onlyReal = false) {
        boolean methodExists = false
        try {
            MetaMethod existingMethod = mc.pickMethod(methodName, parameterTypes)
            if (existingMethod && existingMethod.isStatic() == staticScope && (!onlyReal || isRealMethod(existingMethod)) && parameterTypes.length == existingMethod.parameterTypes.length)  {
                methodExists = true
            }
        } catch (MethodSelectionException mse) {
            // the metamethod already exists with multiple signatures, must check if the exact method exists
            methodExists = mc.methods.contains { MetaMethod existingMethod ->
                existingMethod.name == methodName && existingMethod.isStatic() == staticScope && (!onlyReal || isRealMethod(existingMethod)) && ((!parameterTypes && !existingMethod.parameterTypes) || Arrays.equals(parameterTypes, existingMethod.getNativeParameterTypes()))
            }
        }
    }

    @CompileStatic
    private static boolean isRealMethod(MetaMethod existingMethod) {
        existingMethod instanceof CachedMethod
    }

    /**
     * Whether an argument list is one a tag can be called with.
     *
     * <p>A tag takes attributes, a body, or both, which is none, one, or two arguments whose first is
     * a Map. Anything else the switch below reduces to a call with no attributes and no body, silently
     * dropping what was written - so a name that is both a tag and an ordinary overload, a tag
     * {@code foo(Map)} beside a helper {@code foo(String, String)}, would run the tag with nothing.
     * Such a call is left to the method lookup further down, which finds the overload.
     *
     * <p>Where the shapes overlap the tag wins, deliberately. One CharSequence argument is a valid
     * body, so {@code format('x')} beside a helper {@code format(String)} takes the tag; so does a
     * call with no arguments beside a zero-argument helper, and {@code (Map, anything)} beside a
     * {@code (Map, List)} helper. These are shapes a tag is legitimately called with, and preferring
     * whichever overload matched would invoke the tag library's own method without capturing what it
     * writes, which is how a page has always dispatched them.</p>
     *
     * @param args the arguments the call was made with
     * @return true when the call can be treated as a tag invocation
     */
    @CompileStatic
    private static boolean matchesTagShape(Object[] args) {
        switch (args.length) {
            case 0:
            case 1:
                return true
            case 2:
                return args[0] instanceof Map
            default:
                return false
        }
    }

    @CompileStatic
    private static Object[] makeObjectArray(Object args) {
        args instanceof Object[] ? (Object[]) args : new Object[] { args }
    }

    @CompileStatic
    static Object methodMissingForTagLib(MetaClass mc, Class type, TagLibraryLookup gspTagLibraryLookup, String namespace, String name, Object argsParam, boolean addMethodsToMetaClass) {
        Object[] args = makeObjectArray(argsParam)
        try {
            GroovyObject tagBean = gspTagLibraryLookup.lookupTagLibrary(namespace, name)
            if (tagBean != null) {
                if ((TagMethodInvoker.getClosureTagProperty(tagBean, name) instanceof Closure || TagMethodInvoker.hasInvokableTagMethod(tagBean, name)) &&
                        matchesTagShape(args)) {
                    if (addMethodsToMetaClass) {
                        registerMethodMissingForTags(mc, gspTagLibraryLookup, namespace, name)
                    }
                    return invokeTagForMethodCall(gspTagLibraryLookup, namespace, name, args)
                }
                MetaClass tagBeanMc = tagBean.getMetaClass()
                List<MetaMethod> candidates = tagBeanMc.respondsTo((Object) tagBean, name, args)
                if (!candidates.isEmpty()) {
                    MetaMethod method = candidates.get(0)
                    if (addMethodsToMetaClass) {
                        // add all methods with the same name to metaclass at once to prevent "wrong number of arguments" exception
                        for (MetaMethod m : tagBeanMc.respondsTo((Object) tagBean, name)) {
                            addTagLibMethodToMetaClass(tagBean, m, mc)
                        }
                    }
                    return method.invoke(tagBean, args)
                }
            }
        }
        catch (GroovyRuntimeException e) {
            // Callers are compiled statically, so unwrap here what a dynamic call site would have unwrapped
            throw ScriptBytecodeAdapter.unwrap(e)
        }
        throw new MissingMethodException(name, type, args)
    }

    /**
     * Reads the arguments of a call that {@link #matchesTagShape} accepts as attributes and a body.
     *
     * <p>A tag may write to its attributes, so a call without any still gets a map of its own.
     */
    @CompileStatic
    private static Object invokeTagForMethodCall(TagLibraryLookup gspTagLibraryLookup, String namespace, String name, Object[] args) {
        Map attrs = null
        Object body = null
        if (args.length == 2) {
            attrs = (Map) args[0]
            body = args[1]
        } else if (args.length == 1) {
            Object argument = args[0]
            if (argument instanceof Map) {
                attrs = (Map) argument
            } else if (argument instanceof Closure || argument instanceof CharSequence) {
                body = argument
            } else {
                attrs = new LinkedHashMap<String, Object>()
                attrs.put(name, argument)
            }
        }
        if (attrs == null) {
            attrs = new LinkedHashMap<String, Object>()
        }
        captureTagOutputForMethodCall(gspTagLibraryLookup, namespace, name, attrs, body)
    }

    @Deprecated(since = '8.0.0')
    static addTagLibMethodToMetaClass(final GroovyObject tagBean, final MetaMethod method, final MetaClass mc) {
        Class[] paramTypes = method.nativeParameterTypes
        Closure methodMissingClosure = null
        switch (paramTypes.length) {
            case 0:
                methodMissingClosure = { ->
                    method.invoke(tagBean, EMPTY_OBJECT_ARRAY)
                }
                break
            case 1:
                if (paramTypes[0] == Closure) {
                    methodMissingClosure = { Closure body ->
                        method.invoke(tagBean, body)
                    }
                } else if (paramTypes[0] == Map) {
                    methodMissingClosure = { Map attrs ->
                        method.invoke(tagBean, attrs)
                    }
                } else {
                    methodMissingClosure = { Object attrs ->
                        method.invoke(tagBean, attrs)
                    }
                }
                break
            case 2:
                if (paramTypes[0] == Map) {
                    if (paramTypes[1] == Closure) {
                        methodMissingClosure = { Map attrs, Closure body ->
                            method.invoke(tagBean, attrs, body)
                        }
                    } else if (paramTypes[1] == CharSequence) {
                        methodMissingClosure = { Map attrs, CharSequence body ->
                            method.invoke(tagBean, attrs, body)
                        }
                    } else if (paramTypes[1] == String) {
                        methodMissingClosure = { Map attrs, String body ->
                            method.invoke(tagBean, attrs, body)
                        }
                    } else {
                        methodMissingClosure = { Map attrs, Object body ->
                            method.invoke(tagBean, attrs, body)
                        }
                    }
                }
                break
        }
        if (methodMissingClosure != null) {
            synchronized(mc) {
                ((GroovyObject) mc).setProperty(method.name, methodMissingClosure)
            }
        }
    }
}
