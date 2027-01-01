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
package org.grails.taglib;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import groovy.lang.GroovyObject;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

import grails.core.GrailsApplication;
import grails.core.GrailsClass;
import grails.core.gsp.GrailsTagLibClass;
import grails.core.support.GrailsApplicationAware;
import org.grails.core.artefact.gsp.TagLibArtefactHandler;
import org.grails.core.exceptions.GrailsConfigurationException;
import org.grails.taglib.encoder.WithCodecHelper;

/**
 * Looks up tag library instances.
 *
 * <p>The tags of every tag library are known once the lookup is initialized, but the tag library
 * beans themselves are obtained from the application context only once all singletons of the context
 * exist, or when a tag is first looked up if that comes sooner. Every tag library is given this
 * lookup, so obtaining them while the lookup itself was being created made each of them depend on a
 * bean that did not exist yet, which an application that does not allow circular references cannot
 * start with.</p>
 *
 * @author Graeme Rocher
 * @since 1.1
 */
public class TagLibraryLookup implements ApplicationContextAware, GrailsApplicationAware, InitializingBean, SmartInitializingSingleton {
    protected ApplicationContext applicationContext;
    protected GrailsApplication grailsApplication;
    protected Map<String, Map<String, Object>> tagNamespaces = new LinkedHashMap<>();
    protected Map<String, NamespacedTagDispatcher> namespaceDispatchers = new LinkedHashMap<>();
    protected Map<String, Set<String>> tagsThatReturnObjectForNamespace = new LinkedHashMap<>();
    protected Map<String, Map<String, Map<String, Object>>> encodeAsForTagNamespaces = new LinkedHashMap<>();

    public void afterPropertiesSet() throws Exception {
        if (grailsApplication == null || applicationContext == null) {
            return;
        }

        try {
            registerTagLibraries();
        } catch (GrailsConfigurationException e) {
            // ignore exception
        }
        registerTemplateNamespace();

        registerNamespaceDispatchers();
    }

    private void registerNamespaceDispatchers() {
        for (String namespace : tagNamespaces.keySet()) {
            registerNamespaceDispatcher(namespace);
        }
    }

    protected void registerNamespaceDispatcher(String namespace) {
        namespaceDispatchers.put(namespace, new NamespacedTagDispatcher(namespace, null, grailsApplication, this));
    }

    protected void registerTagLibraries() {
        GrailsClass[] taglibs = grailsApplication.getArtefacts(TagLibArtefactHandler.TYPE);
        for (GrailsClass grailsClass : taglibs) {
            registerTagLib((GrailsTagLibClass) grailsClass, true);
        }
    }

    protected void registerTemplateNamespace() {
        namespaceDispatchers.put(TemplateNamespacedTagDispatcher.TEMPLATE_NAMESPACE, new TemplateNamespacedTagDispatcher(null, grailsApplication, this));
    }

    /**
     * Registers a tag library for lookup. Each of the tags in the
     * library is mapped by namespace:name to the taglib bean. If the
     * taglib has already been registered, this method will override
     * the existing information and update the tags to use the new
     * version.
     * @param taglib The taglib descriptor class.
     */
    public void registerTagLib(GrailsTagLibClass taglib) {
        registerTagLib(taglib, false);
        // A tag library registered after startup, as one reloaded during development or mocked in a
        // unit test is, is obtained from the application context straight away.
        Map<String, Object> tags = tagNamespaces.get(taglib.getNamespace());
        if (tags != null) {
            for (String tagName : taglib.getTagNames()) {
                resolve(tags.get(tagName));
            }
        }
    }

    /**
     * Obtains the tag library beans registered while the lookup was initialized, once every singleton
     * of the application context exists, so a tag library that cannot be created still stops the
     * application from starting.
     */
    @Override
    public void afterSingletonsInstantiated() {
        for (Map<String, Object> tags : tagNamespaces.values()) {
            for (Object tagLibrary : tags.values()) {
                resolve(tagLibrary);
            }
        }
    }

    private void registerTagLib(GrailsTagLibClass taglib, boolean isInitialization) {
        String namespace = taglib.getNamespace();

        if (!isInitialization) {
            registerNamespaceDispatcher(namespace);
        }
        Set<String> tagsThatReturnObject = tagsThatReturnObjectForNamespace.get(namespace);
        if (tagsThatReturnObject == null) {
            tagsThatReturnObject = new HashSet<>();
            tagsThatReturnObjectForNamespace.put(namespace, tagsThatReturnObject);
        }
        Map<String, Object> tags = tagNamespaces.get(namespace);
        if (tags == null) {
            tags = new HashMap<>();
            tagNamespaces.put(namespace, tags);
        }

        for (String tagName : taglib.getTagNames()) {
            putTagLib(tags, tagName, taglib);
            tagsThatReturnObject.remove(tagName);
        }
        for (String tagName : taglib.getTagNamesThatReturnObject()) {
            tagsThatReturnObject.add(tagName);
        }

        Map<String, Map<String, Object>> encodeAsForTagNamespace = encodeAsForTagNamespaces.get(namespace);
        if (encodeAsForTagNamespace == null) {
            encodeAsForTagNamespace = new HashMap<>();
            encodeAsForTagNamespaces.put(namespace, encodeAsForTagNamespace);
        }

        Map<String, Object> defaultEncodeAsForTagLib = null;
        if (taglib.getDefaultEncodeAs() != null) {
            defaultEncodeAsForTagLib = Collections.unmodifiableMap(WithCodecHelper.makeSettingsCanonical(taglib.getDefaultEncodeAs()));
        }

        for (String tagName : taglib.getTagNames()) {
            Object codecInfo = taglib.getEncodeAsForTag(tagName);
            Map<String, Object> codecInfoMap = WithCodecHelper.mergeSettingsAndMakeCanonical(codecInfo, defaultEncodeAsForTagLib);
            if (codecInfoMap != null) {
                encodeAsForTagNamespace.put(tagName, codecInfoMap);
            }
        }
    }

    /**
     * Maps a tag to the bean of its tag library. The bean is obtained from the application context
     * when it is first needed rather than here, see {@link TagLibraryLookup}.
     *
     * @param tags The tags of the namespace, by name
     * @param name The tag name
     * @param taglib The tag library declaring the tag
     */
    protected void putTagLib(Map<String, Object> tags, String name, GrailsTagLibClass taglib) {
        tags.put(name, new TagLibraryBean(applicationContext, taglib.getFullName()));
    }

    /**
     * Looks up a tag library for the given namespace and tag name.
     *
     * @param namespace The tag library namespace
     * @param tagName The tag name
     * @return The tag library or null if it wasn't found
     */
    public GroovyObject lookupTagLibrary(String namespace, String tagName) {
        Map<String, Object> tags = tagNamespaces.get(namespace);
        if (tags == null) {
            return null;
        }
        return (GroovyObject) resolve(tags.get(tagName));
    }

    private static Object resolve(Object tagLibrary) {
        return tagLibrary instanceof TagLibraryBean bean ? bean.get() : tagLibrary;
    }

    public boolean doesTagReturnObject(String namespace, String tagName) {
        Set<String> tagsThatReturnObject = tagsThatReturnObjectForNamespace.get(namespace);
        return tagsThatReturnObject != null && tagsThatReturnObject.contains(tagName);
    }

    public Map<String, Object> getEncodeAsForTag(String namespace, String tagName) {
        Map<String, Map<String, Object>> encodeAsForTagNamespace = encodeAsForTagNamespaces.get(namespace);
        return encodeAsForTagNamespace != null ? encodeAsForTagNamespace.get(tagName) : null;
    }

    /**
     * Looks up a namespace dispatcher for the given namespace
     * @param namespace The namespace
     * @return The NamespacedTagDispatcher
     */
    public NamespacedTagDispatcher lookupNamespaceDispatcher(String namespace) {
        return namespaceDispatchers.get(namespace);
    }

    /**
     * Returns whether the given namespace is in use
     * @param namespace The namespace
     * @return true if it is in use
     */
    public boolean hasNamespace(String namespace) {
        return namespaceDispatchers.containsKey(namespace);
    }

    /**
     * @return The namespaces available
     */
    public Set<String> getAvailableNamespaces() {
        return namespaceDispatchers.keySet();
    }

    /**
     * Clears all internal tag library caches. This should be called during
     * test cleanup to prevent stale tag library references from leaking
     * between test contexts.
     */
    public void clear() {
        tagNamespaces.clear();
        namespaceDispatchers.clear();
        tagsThatReturnObjectForNamespace.clear();
        encodeAsForTagNamespaces.clear();
    }

    public Set<String> getAvailableTags(String namespace) {
        Map<String, Object> tags = tagNamespaces.get(namespace);
        if (tags == null) {
            return Collections.emptySet();
        }
        return tags.keySet();
    }

    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    public void setGrailsApplication(GrailsApplication grailsApplication) {
        this.grailsApplication = grailsApplication;
    }

    /**
     * The bean of a tag library, obtained from the application context the first time it is asked
     * for and kept from then on. It is obtained without a lock, which the context may itself be
     * waiting on another thread for; two threads asking at once are both handed the tag library's
     * singleton.
     */
    private static final class TagLibraryBean {

        private final ApplicationContext applicationContext;
        private final String beanName;
        private volatile Object bean;

        private TagLibraryBean(ApplicationContext applicationContext, String beanName) {
            this.applicationContext = applicationContext;
            this.beanName = beanName;
        }

        private Object get() {
            Object resolved = bean;
            if (resolved == null) {
                resolved = applicationContext.getBean(beanName);
                bean = resolved;
            }
            return resolved;
        }
    }
}
