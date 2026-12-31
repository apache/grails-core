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
package grails.plugin.formfields

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.context.request.RequestContextHolder

import grails.core.GrailsApplication
import grails.plugins.GrailsPlugin
import grails.plugins.GrailsPluginManager
import grails.util.GrailsNameUtils
import org.grails.datastore.mapping.model.types.ManyToMany
import org.grails.datastore.mapping.model.types.ManyToOne
import org.grails.datastore.mapping.model.types.OneToMany
import org.grails.datastore.mapping.model.types.OneToOne
import org.grails.scaffolding.model.property.Constrained
import org.grails.web.gsp.io.GrailsConventionGroovyPageLocator
import org.grails.web.servlet.mvc.GrailsWebRequest

import static org.grails.io.support.GrailsResourceUtils.appendPiecesForUri

@Slf4j
@CompileStatic
class FormFieldsTemplateService {

    public static final String SETTING_WIDGET_PREFIX = 'grails.plugin.fields.widgetPrefix'
    public static final String DISABLE_LOOKUP_CACHE = 'grails.plugin.fields.disableLookupCache'
    private static final String THEMES_FOLDER = '_themes'

    private static final Map<String, String> NO_TEMPLATE = Collections.emptyMap()

    /**
     * The name of each class in a template path, followed by those of its superclasses and interfaces in the order they
     * are searched. A {@link ClassValue} holds the names on the class itself, so a reloaded class is not retained.
     */
    private static final ClassValue<List<String>> TYPE_NAMES = new ClassValue<List<String>>() {

        @Override
        protected List<String> computeValue(Class<?> type) {
            return toTypeNames(type, BeanPropertyAccessorImpl.getSuperclassesAndInterfaces(type))
        }
    }

    private final ConcurrentMap<TemplateLookup, Map<String, String>> templates = new ConcurrentHashMap<>()
    private final ConcurrentMap<String, String> templateNames = new ConcurrentHashMap<>()
    private volatile String resolvedWidgetPrefix

    @Autowired
    GrailsApplication grailsApplication

    @Autowired
    GrailsConventionGroovyPageLocator groovyPageLocator

    @Autowired
    GrailsPluginManager pluginManager

    String getWidgetPrefix() {
        if (!shouldCache) {
            return resolveWidgetPrefix()
        }
        String prefix = resolvedWidgetPrefix
        if (prefix == null) {
            prefix = resolveWidgetPrefix()
            resolvedWidgetPrefix = prefix
        }
        return prefix
    }

    String getTemplateFor(String property) {
        // The cache holds neither a null key nor a null value
        if (!shouldCache || property == null) {
            return resolveTemplateName(property)
        }
        String name = templateNames.get(property)
        if (name == null) {
            name = resolveTemplateName(property)
            if (name != null) {
                templateNames.put(property, name)
            }
        }
        return name
    }

    Map findTemplate(BeanPropertyAccessor propertyAccessor, String templateName, String templatesFolder, String theme = null) {
        TemplateLookup lookup = templateLookup(propertyAccessor, templateName, templatesFolder, theme)
        if (!shouldCache) {
            return findFirstTemplate(resolveCandidateTemplatePaths(lookup))
        }

        // The candidate paths are only built the first time, from nothing but the lookup they are cached for
        Map<String, String> template = templates.get(lookup)
        if (template == null) {
            template = findFirstTemplate(resolveCandidateTemplatePaths(lookup))
            templates.put(lookup, template ?: NO_TEMPLATE)
        }
        return template ?: null
    }

    static String toPropertyNameFormat(Class type) {
        def propertyNameFormat = GrailsNameUtils.getLogicalPropertyName(type.canonicalName, '')
        if (propertyNameFormat.endsWith('[]')) {
            propertyNameFormat = propertyNameFormat - '[]' + 'Array'
        }
        return propertyNameFormat
    }

    private List<String> candidateTemplatePaths(TemplateLookup lookup, String themeFolder) {
        String controllerNamespace = lookup.controllerNamespace()
        String controllerName = lookup.controllerName()
        String actionName = lookup.actionName()
        String templateName = lookup.templateName()
        String templatesFolder = lookup.templatesFolder()
        String propertyName = lookup.propertyName()
        List<String> beanTypeNames = lookup.beanTypeNames()
        List<String> propertyTypeNames = lookup.propertyTypeNames()
        String propertyTypeName = propertyTypeNames ? propertyTypeNames.first() : null

        List<String> templateResolveOrder = []

        // if we have a widget look in `grails-app/views/_fields/<templateFolder>/_field.gsp`
        if (templatesFolder) {
            templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, templatesFolder, templateName)
        }

        // if there is a controller namespace for the current request any template in its views directory takes priority
        if (controllerNamespace) {
            // first try action-specific templates
            templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, actionName, propertyName, themeFolder, templateName)
            if (propertyTypeName) templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, actionName, themeFolder, propertyTypeName, templateName)
            templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, actionName, themeFolder, templateName)

            // then general templates for the controller
            templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, propertyName, themeFolder, templateName)
            if (propertyTypeName) templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, themeFolder, propertyTypeName, templateName)
            templateResolveOrder << appendPiecesForUri('/', controllerNamespace, controllerName, themeFolder, templateName)
        }

        // if there is a controller for the current request any template in its views directory takes priority
        if (controllerName) {
            // first try action-specific templates
            templateResolveOrder << appendPiecesForUri('/', controllerName, actionName, propertyName, themeFolder, templateName)
            if (propertyTypeName) templateResolveOrder << appendPiecesForUri('/', controllerName, actionName, themeFolder, propertyTypeName, templateName)
            templateResolveOrder << appendPiecesForUri('/', controllerName, actionName, themeFolder, templateName)

            // then general templates for the controller
            templateResolveOrder << appendPiecesForUri('/', controllerName, propertyName, themeFolder, templateName)
            if (propertyTypeName) templateResolveOrder << appendPiecesForUri('/', controllerName, themeFolder, propertyTypeName, templateName)
            templateResolveOrder << appendPiecesForUri('/', controllerName, themeFolder, templateName)
        }

        // if we have a bean type look in `grails-app/views/_fields/<beanType>/<propertyName>/_field.gsp` and equivalent for superclasses
        for (String beanTypeName : beanTypeNames) {
            templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, beanTypeName, propertyName, templateName)
        }

        // if this is an association property look in `grails-app/views/_fields/<associationType>/_field.gsp`
        String associationPath = lookup.associationPath()
        if (associationPath) {
            templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, associationPath, templateName)
        }

        // if we have a domain constraint widget look in `grails-app/views/_fields/<widget>/_field.gsp`
        String widget = lookup.widget()
        if (widget) {
            templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, widget, templateName)
        }

        // if we have a property type look in `grails-app/views/_fields/<propertyType>/_field.gsp` and equivalent for superclasses
        for (String typeName : propertyTypeNames) {
            templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, typeName, templateName)
        }

        // if nothing else is found fall back to a default (even this may not exist for f:input)
        templateResolveOrder << appendPiecesForUri('/_fields', themeFolder, 'default', templateName)

        templateResolveOrder
    }

    protected String getWidget(Constrained cp, Class propertyType) {
        if (null == cp) {
            return null
        }
        String widget = null
        if (cp.widget) {
            widget = cp.widget
        } else if (cp.password) {
            widget = 'password'
        } else if (CharSequence.isAssignableFrom(propertyType)) {
            if (cp.url) {
                widget = 'url'
            } else if (cp.creditCard) {
                widget = 'creditCard'
            } else if (cp.email) {
                widget = 'email'
            }
        }
        return widget
    }

    private String resolveWidgetPrefix() {
        return grailsApplication?.config?.getProperty(SETTING_WIDGET_PREFIX, 'widget-')
    }

    private String resolveTemplateName(String templateProperty) {
        grailsApplication?.config?.getProperty("grails.plugin.fields.$templateProperty", templateProperty) ?: templateProperty
    }

    private TemplateLookup templateLookup(BeanPropertyAccessor propertyAccessor, String templateName, String templatesFolder, String theme) {
        GrailsWebRequest webRequest = grailsWebRequest
        String controllerNamespace = webRequest?.controllerNamespace
        String controllerName = webRequest?.controllerName
        Class beanType = propertyAccessor.beanType
        Class propertyType = propertyAccessor.propertyType

        // Only the paths of a controller and of a bean type have the name of the property in them. Without either, each
        // name would be cached separately for the same paths.
        String propertyName = controllerNamespace || controllerName || beanType != null ? propertyAccessor.propertyName : null

        boolean builtInAccessor = usesBuiltInSuperclasses(propertyAccessor)
        List<String> beanTypeNames = beanType == null
                ? Collections.<String> emptyList()
                : (builtInAccessor ? TYPE_NAMES.get(beanType) : toTypeNames(beanType, propertyAccessor.beanSuperclasses))
        List<String> propertyTypeNames = propertyType == null
                ? Collections.<String> emptyList()
                : (builtInAccessor ? TYPE_NAMES.get(propertyType) : toTypeNames(propertyType, propertyAccessor.propertyTypeSuperclasses))

        return new TemplateLookup(controllerNamespace, controllerName, webRequest?.actionName, templateName, templatesFolder, theme,
                beanTypeNames, propertyName, propertyTypeNames,
                getAssociationPath(propertyAccessor), getWidget(propertyAccessor.constraints, propertyType))
    }

    private static boolean usesBuiltInSuperclasses(BeanPropertyAccessor propertyAccessor) {
        Class<?> accessorClass = propertyAccessor.getClass()
        return accessorClass == BeanPropertyAccessorImpl ||
                accessorClass == DelegatingBeanPropertyAccessorImpl ||
                accessorClass == PropertyPathAccessor
    }

    private static List<String> toTypeNames(Class<?> type, List<Class> superclasses) {
        if (!superclasses) {
            return List.of(toPropertyNameFormat(type))
        }
        List<String> names = new ArrayList<>(superclasses.size() + 1)
        names.add(toPropertyNameFormat(type))
        for (Class superclass : superclasses) {
            if (superclass != null) {
                names.add(toPropertyNameFormat(superclass))
            }
        }
        return List.copyOf(names)
    }

    private List<String> resolveCandidateTemplatePaths(TemplateLookup lookup) {
        if (lookup.theme()) {
            // if theme is specified, first resolve all theme paths and then all the default paths
            return candidateTemplatePaths(lookup, THEMES_FOLDER + '/' + lookup.theme()) + candidateTemplatePaths(lookup, null)
        }
        return candidateTemplatePaths(lookup, null)
    }

    private Map<String, String> findFirstTemplate(List<String> candidatePaths) {
        candidatePaths.findResult { String path ->
            log.debug('looking for template with path {}', path)
            def source = groovyPageLocator.findTemplateByPath(path)
            if (source) {
                Map template = [path: path]
                GrailsPlugin plugin = pluginManager.allPlugins.find {
                    source.URI.startsWith(it.pluginPath)
                }
                template.plugin = plugin?.name
                log.debug('found template {}{}', template.path, plugin ? " in $template.plugin plugin" : '')
                return template
            }
            return null
        }
    }

    private boolean getShouldCache() {
        // If not explicitly specified, templates will be cached
        Boolean cacheDisabled = grailsApplication?.config?.getProperty(DISABLE_LOOKUP_CACHE, Boolean, Boolean.FALSE)
        return !cacheDisabled
    }

    private static String getAssociationPath(BeanPropertyAccessor propertyAccessor) {
        switch (propertyAccessor.domainProperty) {
            case OneToOne: return 'oneToOne'
            case OneToMany: return 'oneToMany'
            case ManyToMany: return 'manyToMany'
            case ManyToOne: return 'manyToOne'
            default: return null
        }
    }

    private static GrailsWebRequest getGrailsWebRequest() {
        RequestContextHolder.requestAttributes as GrailsWebRequest
    }

    /**
     * Everything the candidate paths of a template are built from. The cache of the service holds it for as long as the
     * service lives, so it is made of names alone: neither the accessor, which retains the root bean and the property
     * value, nor a class, which retains its class loader after a reload.
     */
    private static record TemplateLookup(
        String controllerNamespace, String controllerName, String actionName,
        String templateName, String templatesFolder, String theme,
        List<String> beanTypeNames, String propertyName, List<String> propertyTypeNames,
        String associationPath, String widget) { }

}
