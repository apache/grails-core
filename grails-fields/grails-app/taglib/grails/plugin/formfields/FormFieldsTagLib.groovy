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

import java.sql.Blob
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime

import groovy.transform.CompileDynamic
import groovy.util.logging.Slf4j
import groovy.xml.MarkupBuilder
import groovy.xml.MarkupBuilderHelper
import org.codehaus.groovy.runtime.InvokerHelper

import jakarta.servlet.http.HttpServletRequest

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.context.EnvironmentAware
import org.springframework.context.MessageSource
import org.springframework.context.NoSuchMessageException
import org.springframework.core.env.Environment
import org.springframework.validation.FieldError
import org.springframework.web.servlet.LocaleResolver

import grails.compiler.GrailsCompileStatic
import grails.gorm.validation.DisplayType
import org.grails.buffer.FastStringWriter
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.PersistentEntity
import org.grails.datastore.mapping.model.PersistentProperty
import org.grails.datastore.mapping.model.types.Association
import org.grails.datastore.mapping.model.types.Basic
import org.grails.datastore.mapping.model.types.Embedded
import org.grails.datastore.mapping.model.types.ManyToMany
import org.grails.datastore.mapping.model.types.ManyToOne
import org.grails.datastore.mapping.model.types.OneToMany
import org.grails.datastore.mapping.model.types.OneToOne
import org.grails.encoder.CodecLookup
import org.grails.gsp.GroovyPage
import org.grails.scaffolding.model.DomainModelService
import org.grails.scaffolding.model.property.Constrained
import org.grails.scaffolding.model.property.DomainProperty
import org.grails.scaffolding.model.property.DomainPropertyFactory
import org.grails.web.servlet.mvc.GrailsWebRequest

import static FormFieldsTemplateService.toPropertyNameFormat

@Slf4j
@GrailsCompileStatic
class FormFieldsTagLib implements EnvironmentAware {

    static final namespace = 'f'

    static final String STACK_PAGE_SCOPE_VARIABLE = 'f:with:stack'
    private static final List<String> DECIMAL_TYPES = ['double', 'float', 'bigdecimal']
    private static final List<Class<?>> DATE_TYPES = [
            Date, Calendar, java.sql.Date, java.sql.Time, java.sql.Timestamp,
            LocalDate, LocalDateTime, Instant, ZonedDateTime, OffsetDateTime
    ].asImmutable() as List<Class<?>>

    private static final String THEME_ATTR = 'theme'
    private static final String WIDGET_ATTR = 'widget'
    private static final String WRAPPER_ATTR = 'wrapper'
    private static final String TEMPLATES_ATTR = 'templates'
    private static final String PROPERTY_ATTR = 'property'
    private static final String BEAN_ATTR = 'bean'
    public static final String DISPLAY_STYLE = 'displayStyle'

    @Value('${grails.plugin.fields.localizeNumbers:true}')
    Boolean localizeNumbers

    List<String> exclusionsList = ['id', 'dateCreated', 'lastUpdated']

    List<String> exclusionsInput = ['version', 'dateCreated', 'lastUpdated']

    List<String> exclusionsDisplay = ['version', 'dateCreated', 'lastUpdated']

    enum ExclusionType {
        List, Display, Input
    }

    FormFieldsTemplateService formFieldsTemplateService
    BeanPropertyAccessorFactory beanPropertyAccessorFactory
    DomainPropertyFactory fieldsDomainPropertyFactory

    @Autowired(required = false)
    Collection<MappingContext> mappingContexts

    DomainModelService domainModelService
    LocaleResolver localeResolver
    CodecLookup codecLookup
    MessageSource messageSource

    static defaultEncodeAs = [taglib: 'raw']

    /**
     * Reads the {@code grails.plugin.fields.exclusions} settings, each given as a comma-separated
     * value or as a list. They are bound rather than injected with {@code @Value}, which cannot read
     * a list from {@code application.yml}, because Grails exposes such a list element by element.
     */
    @Override
    void setEnvironment(Environment environment) {
        Binder binder = Binder.get(environment)
        exclusionsList = binder.bind('grails.plugin.fields.exclusions.list', Bindable.listOf(String)).orElse(exclusionsList)
        exclusionsInput = binder.bind('grails.plugin.fields.exclusions.input', Bindable.listOf(String)).orElse(exclusionsInput)
        exclusionsDisplay = binder.bind('grails.plugin.fields.exclusions.display', Bindable.listOf(String)).orElse(exclusionsDisplay)
    }

    class BeanAndPrefix {
        Object bean
        String prefix
        Map<String, Object> innerAttributes = [:]
    }

    class BeanAndPrefixStack extends Stack<BeanAndPrefix> {
        Object getBean() {
            empty() ? null : peek().bean
        }

        String getPrefix() {
            empty() ? null : peek().prefix
        }

        Map<String, Object> getInnerAttributes() {
            empty() ? [:] : peek().innerAttributes
        }

        String toString() {
            bean?.toString() ?: ''
        }
    }

    BeanAndPrefixStack getBeanStack() {
        if (!pageScope.hasVariable(STACK_PAGE_SCOPE_VARIABLE)) {
            pageScope.setVariable(STACK_PAGE_SCOPE_VARIABLE, new BeanAndPrefixStack())
        }
        (BeanAndPrefixStack) pageScope.variables.get(STACK_PAGE_SCOPE_VARIABLE)
    }

    /**
     * @attr bean REQUIRED Name of the source bean in the GSP model.
     * @attr prefix Prefix to add to input element names.
     */
    def with = { Map attrs, Closure body ->
        renderWith(attrs, body)
    }

    private void renderWith(Map attrs, Closure body) {
        if (!attrs[BEAN_ATTR]) throwTagError("Tag [with] is missing required attribute [$BEAN_ATTR]")
        BeanAndPrefix beanPrefix = resolveBeanAndPrefix(attrs[BEAN_ATTR], attrs.prefix, attrs)
        try {
            beanStack.push(beanPrefix)
            out << body.call()
        } finally {
            beanStack.pop()
        }
    }

    /**
     * @attr bean REQUIRED Name of the source bean in the GSP model.
     * @attr order A comma-separated list of properties to include in provided order
     * @attr except A comma-separated list of properties to exclude from the generated list of input fields
     * @attr prefix Prefix to add to input element names.
     */
    def all = { Map attrs ->
        renderAll(attrs)
    }

    private void renderAll(Map attrs) {
        if (!attrs[BEAN_ATTR]) throwTagError("Tag [all] is missing required attribute [$BEAN_ATTR]")
        BeanAndPrefix beanPrefix = resolveBeanAndPrefix(attrs[BEAN_ATTR], attrs.prefix, attrs)
        try {
            beanStack.push(beanPrefix)
            Object bean = resolveBean(attrs[BEAN_ATTR])
            String prefix = resolvePrefix(attrs.prefix)
            PersistentEntity domainClass = resolveDomainClass(bean)
            if (domainClass) {
                for (DomainProperty property : resolvePersistentProperties(domainClass, attrs)) {
                    out << field([bean: bean, property: property.name, prefix: prefix])
                }
            } else {
                throwTagError('Tag [all] currently only supports domain types')
            }
        } finally {
            beanStack.pop()
        }
    }

    /**
     * @attr bean Name of the source bean in the GSP model.
     * @attr property REQUIRED The name of the property to display. This is resolved
     * against the specified bean or the bean in the current scope.
     * @attr value Specifies the initial value to display in the field. The default is
     * the current value of the property.
     * @attr default A default initial value to display if the actual property value
     * evaluates to {@code false}.
     * @attr required Specifies whether the user is required to enter a value for this
     * property. By default, this is determined by the constraints of the property.
     * @attr invalid Specifies whether this property is invalid or not. By default, this
     * is determined by whether there are any errors associated with it.
     * @attr label Overrides the default label displayed next to the input field.
     * @attr prefix Prefix to add to input element names.
     * @attr wrapper Specify the folder inside _fields where to look up for the wrapper template.
     * @attr widget Specify the folder inside _fields where to look up for the widget template.
     * @attr templates Specify the folder inside _fields where to look up for the wrapper and widget template.
     * @attr theme Theme name
     * @attr css html css attribute for wrapper (default: field-contain)
     * @attr divClass class for optional div that will be added if set and contain the widget (default: no div created)
     * @attr invalidClass class added to wrapper that if property is invalid. (default: error) Also available for widget.
     * @attr requiredClass class added to wrapper when property is required. (default: required) Also available for widget.
     */
    def field = { Map attrs, Closure body ->
        renderField(attrs, body)
    }

    private void renderField(Map tagAttrs, Closure body) {
        Map attrs = beanStack.innerAttributes + tagAttrs
        if (attrs.containsKey(BEAN_ATTR) && !attrs[BEAN_ATTR]) throwTagError("Tag [field] requires a non-null value for attribute [$BEAN_ATTR]")
        if (!attrs[PROPERTY_ATTR]) throwTagError("Tag [field] is missing required attribute [$PROPERTY_ATTR]")

        Object bean = resolveBean(attrs.remove(BEAN_ATTR))
        String property = removeText(attrs, PROPERTY_ATTR)
        String templatesFolder = removeText(attrs, TEMPLATES_ATTR)
        String fieldFolder = removeText(attrs, WRAPPER_ATTR)
        String widgetFolder = removeText(attrs, WIDGET_ATTR)
        String theme = removeText(attrs, THEME_ATTR)

        BeanPropertyAccessor propertyAccessor = resolveProperty(bean, property)
        if (propertyAccessor.domainProperty instanceof Embedded) {
            Map<String, Object> folders = [templates: templatesFolder, field: fieldFolder, input: widgetFolder, theme: theme]
            renderEmbeddedProperties(bean, propertyAccessor, attrs + folders)
        } else {
            Map model = buildModel(propertyAccessor, attrs)
            Map wrapperAttrs = [:]
            Map widgetAttrs = [:]
            splitAttributes(attrs, widgetAttrs, wrapperAttrs)

            List widgetClasses = [widgetAttrs['class'] ?: '']
            String cssClass = removeText(widgetAttrs, 'invalidClass')
            if (cssClass && model.invalid) {
                widgetClasses << cssClass
            }
            cssClass = removeText(widgetAttrs, 'requiredClass')
            if (cssClass && model.required) {
                widgetClasses << cssClass
            }
            String widgetClass = widgetClasses.join(' ').trim()
            if (widgetClass.isEmpty()) {
                widgetAttrs.remove('class')
            } else {
                widgetAttrs['class'] = widgetClass
            }
            if (hasBody(body)) {
                model.widget = raw(body.call(templateModel(model, widgetAttrs)))
            } else {
                model.widget = renderWidget(propertyAccessor, model, widgetAttrs, widgetFolder ?: templatesFolder, theme)
            }

            String templateName = formFieldsTemplateService.getTemplateFor('wrapper')
            Map template = formFieldsTemplateService.findTemplate(propertyAccessor, templateName, fieldFolder ?: templatesFolder, theme)
            if (template) {
                out << renderTemplate(template, model, wrapperAttrs)
            } else {
                out << renderDefaultField(model, wrapperAttrs)
            }
        }
    }

    /**
     * Renders a collection of beans in a table
     *
     * @attr collection REQUIRED The collection of beans to render
     * @attr domainClass The FQN of the domain class of the elements in the collection.
     * Defaults to the class of the first element in the collection.
     * @attr properties OPTIONAL The list of properties to be shown (table columns).
     * @attr maxProperties OPTIONAL The number of properties displayed when no explicit properties are given, defaults to 7.
     * @attr displayStyle OPTIONAL Determines the display template used for the bean's properties.
     * Defaults to 'table', meaning that 'display-table' templates will be used when available.
     * @attr order A comma-separated list of properties to include in provided order
     * @attr except A comma-separated list of properties to exclude
     * @attr theme Theme name
     * @attr template OPTIONAL The template used when rendering the collection
     */
    def table = { Map attrs, Closure body ->
        renderTable(attrs)
    }

    private void renderTable(Map attrs) {
        Object collection = resolveBean(attrs.remove('collection'))
        PersistentEntity domainClass = null
        if (attrs.containsKey('domainClass')) {
            domainClass = resolveDomainClass(removeText(attrs, 'domainClass'))
        } else if (collection instanceof Collection && collection) {
            domainClass = resolveDomainClass(((Collection) collection).iterator().next())
        }

        if (domainClass) {
            List<Map> columnProperties = []
            for (BeanPropertyAccessor propertyAccessor : resolveProperties(domainClass, attrs)) {
                columnProperties << buildColumnModel(propertyAccessor, attrs)
            }

            String displayStyle = removeText(attrs, DISPLAY_STYLE)
            String theme = removeText(attrs, THEME_ATTR)
            String template = removeText(attrs, 'template') ?: 'table'

            out << g.render(
                template: "/templates/_fields/$template",
                model: attrs + [domainClass: domainClass,
                        domainProperties: columnProperties,
                        columnProperties: columnProperties,
                        collection: collection,
                        displayStyle: displayStyle,
                        theme: theme])
        }
    }

    /**
     * @attr bean Name of the source bean in the GSP model.
     * @attr property REQUIRED The name of the property to display. This is resolved
     * against the specified bean or the bean in the current scope.
     * @attr theme Theme name
     */
    def widget = { Map attrs ->
        renderWidgetTag(attrs)
    }

    private void renderWidgetTag(Map tagAttrs) {
        Object bean = resolveBean(tagAttrs.remove(BEAN_ATTR))
        if (!bean) throwTagError("Tag [input] is missing required attribute [$BEAN_ATTR]")
        if (!tagAttrs[PROPERTY_ATTR]) throwTagError('Tag [input] is missing required attribute [property]')

        Map attrs = getPrefixedAttributes(beanStack.innerAttributes) + tagAttrs

        String property = removeText(attrs, PROPERTY_ATTR)
        String widgetFolder = removeText(attrs, WIDGET_ATTR)
        String theme = removeText(attrs, THEME_ATTR)

        BeanPropertyAccessor propertyAccessor = resolveProperty(bean, property)
        Map model = buildModel(propertyAccessor, attrs)

        out << renderWidget(propertyAccessor, model, attrs, widgetFolder, theme)
    }

    /**
     * @attr bean Name of the source bean in the GSP model.
     * @attr property REQUIRED The name of the property to display. This is resolved
     * against the specified bean or the bean in the current scope.
     * @attr theme Theme name
     */
    def displayWidget = { Map attrs ->
        renderDisplayWidgetTag(attrs)
    }

    private void renderDisplayWidgetTag(Map tagAttrs) {
        Object bean = resolveBean(tagAttrs.remove(BEAN_ATTR))
        if (!bean) throwTagError("Tag [displayWidget] is missing required attribute [$BEAN_ATTR]")
        if (!tagAttrs[PROPERTY_ATTR]) throwTagError('Tag [displayWidget] is missing required attribute [property]')

        Map attrs = getPrefixedAttributes(beanStack.innerAttributes) + tagAttrs

        String property = removeText(attrs, PROPERTY_ATTR)
        String widgetFolder = removeText(attrs, WIDGET_ATTR)
        String theme = removeText(attrs, THEME_ATTR)

        out << renderPropertyDisplay(resolveProperty(bean, property), attrs, 'HTML', widgetFolder, theme)
    }

    /**
     * @attr bean Name of the source bean in the GSP model.
     * @attr property The name of the property to display. This is resolved against the specified bean or the bean in the current scope.
     * @attr order A comma-separated list of properties to include in provided order
     * @attr except A comma-separated list of properties to exclude
     * @attr theme Theme name
     * @attr template OPTIONAL The template used when rendering the domainClass
     */
    def display = { Map attrs, Closure body ->
        renderDisplay(attrs, body)
    }

    private void renderDisplay(Map tagAttrs, Closure body) {
        Map attrs = beanStack.innerAttributes + tagAttrs
        Object bean = resolveBean(attrs.remove(BEAN_ATTR))
        if (!bean) throwTagError("Tag [display] is missing required attribute [$BEAN_ATTR]")

        String property = removeText(attrs, PROPERTY_ATTR)
        String templatesFolder = removeText(attrs, TEMPLATES_ATTR)
        String theme = removeText(attrs, THEME_ATTR)

        if (property == null) {
            PersistentEntity domainClass = resolveDomainClass(bean)
            if (domainClass) {
                String template = removeText(attrs, 'template') ?: 'list'

                List<DomainProperty> properties = resolvePersistentProperties(domainClass, attrs, ExclusionType.Display)
                out << g.render(template: "/templates/_fields/$template", model: attrs + [domainClass: domainClass, domainProperties: properties]) { prop ->
                    out << raw(renderPropertyDisplay(resolveProperty(bean, nameOf(prop)), attrs, 'HTML', templatesFolder, theme))
                }
            }
            return
        }

        String wrapperFolderToUse = removeText(attrs, WRAPPER_ATTR) ?: templatesFolder
        String widgetsFolderToUse = removeText(attrs, WIDGET_ATTR) ?: templatesFolder

        BeanPropertyAccessor propertyAccessor = resolveProperty(bean, property)
        String displayWrapperTemplateName = formFieldsTemplateService.getTemplateFor('displayWrapper')
        Map template = formFieldsTemplateService.findTemplate(propertyAccessor, displayWrapperTemplateName, wrapperFolderToUse, theme)
        boolean bodyGiven = hasBody(body)

        // Without a wrapper the display widget is all that is rendered
        Map displayTemplate = template ? null : findDisplayWidgetTemplate(propertyAccessor, attrs, widgetsFolderToUse, theme)

        if (!template && !displayTemplate && !bodyGiven) {
            // Nothing takes the widget or the rest of the model, as in most cells of a table
            Map displayModel = buildDefaultDisplayModel(propertyAccessor, attrs, 'HTML')
            out << raw(renderDisplayWithoutTemplate(displayModel, attrs, widgetsFolderToUse, theme))
            return
        }

        Map model = buildModel(propertyAccessor, attrs, 'HTML')
        Map wrapperAttrs = [:]
        Map widgetAttrs = [:]
        splitAttributes(attrs, widgetAttrs, wrapperAttrs)

        if (bodyGiven) {
            model.widget = raw(body.call(templateModel(model, widgetAttrs)))
            model.value = body.call(model)
        } else {
            // The attributes of the widget can ask for another style than those of the tag
            Map widgetTemplate = displayTemplate && displayStyleOf(widgetAttrs) == displayStyleOf(attrs) ?
                    displayTemplate :
                    findDisplayWidgetTemplate(propertyAccessor, widgetAttrs, widgetsFolderToUse, theme)
            model.widget = renderDisplayWidget(widgetTemplate, model, widgetAttrs, widgetsFolderToUse, theme)
        }

        if (template) {
            out << renderTemplate(template, model, wrapperAttrs)
        } else {
            out << raw(renderDisplayWidget(displayTemplate, model, attrs, widgetsFolderToUse, theme))
        }
    }

    private Map getPrefixedAttributes(Map attrs) {
        Map widgetAttrs = [:]
        splitAttributes(attrs, widgetAttrs, [:])
        return widgetAttrs
    }

    /**
     * Sorts the attributes with the widget prefix, which is removed from their names, from the ones without it.
     */
    private void splitAttributes(Map<?, ?> attrs, Map widgetAttrs, Map otherAttrs) {
        String prefixAttribute = formFieldsTemplateService.getWidgetPrefix() ?: 'widget-'
        for (Map.Entry<?, ?> attribute : attrs.entrySet()) {
            String name = attribute.key?.toString()
            if (name?.startsWith(prefixAttribute)) {
                widgetAttrs.put(name.replace(prefixAttribute, ''), attribute.value)
            } else {
                otherAttrs.put(attribute.key, attribute.value)
            }
        }
    }

    private static String removeText(Map attrs, String name) {
        attrs.remove(name)?.toString()
    }

    /**
     * The name of what a list template hands to its body: one of the properties it was given, or anything with a name.
     */
    private static String nameOf(Object property) {
        property instanceof PersistentProperty ?
                ((PersistentProperty) property).name :
                InvokerHelper.getProperty(property, 'name')?.toString()
    }

    private static Map templateModel(Map model, Map attrs) {
        Map templateModel = new LinkedHashMap(model)
        templateModel.put('attrs', attrs)
        templateModel.putAll(attrs)
        templateModel
    }

    private CharSequence renderTemplate(Map template, Map model, Map attrs) {
        (CharSequence) g.render(template: template.path, plugin: template.plugin, model: templateModel(model, attrs))
    }

    private CharSequence encodeAsHtml(Object value) {
        value == null ? null : (CharSequence) codecLookup.lookupEncoder('HTML').encode(value.toString())
    }

    // The layout tag comes from whichever layout plugin is installed, if any
    @CompileDynamic
    private void renderEmbeddedProperties(Object bean, BeanPropertyAccessor propertyAccessor, Map attrs) {
        def legend = resolveMessage(propertyAccessor.labelKeys, propertyAccessor.defaultLabel)
        out << applyLayout(name: '_fields/embedded', params: [type: toPropertyNameFormat(propertyAccessor.propertyType), legend: legend]) {
            Embedded prop = (Embedded) propertyAccessor.domainProperty
            for (embeddedProp in resolvePersistentProperties(prop.associatedEntity, attrs)) {
                def propertyPath = "${propertyAccessor.pathFromRoot}.${embeddedProp.name}"
                out << field(bean: bean, property: propertyPath, prefix: attrs.prefix, default: attrs.default, field: attrs.field, widget: attrs.widget, theme: attrs[THEME_ATTR])
            }
        }
    }

    private BeanPropertyAccessor resolveProperty(Object bean, String propertyPath) {
        beanPropertyAccessorFactory.accessorFor(bean, propertyPath)
    }

    private List<BeanPropertyAccessor> resolveProperties(PersistentEntity domainClass, Map attrs) {
        // Starting point for the bean property resolver
        Object bean = domainClass.javaClass.newInstance()

        resolvePropertyNames(domainClass, attrs).collect { String propertyPath ->
            beanPropertyAccessorFactory.accessorFor(bean, propertyPath)
        }
    }

    private List<String> resolvePropertyNames(PersistentEntity domainClass, Map attrs) {
        if (attrs.containsKey('order')) {
            return getList(attrs.order)
        } else if (attrs.containsKey('properties')) {
            return getList(attrs.remove('properties'))
        } else {
            List<String> properties = resolvePersistentProperties(domainClass, attrs, ExclusionType.List)*.name
            int maxProperties = attrs.containsKey('maxProperties') ? removeText(attrs, 'maxProperties').toBigDecimal().intValue() : 7
            if (maxProperties && properties.size() > maxProperties) {
                properties = properties[0..<maxProperties]
            }
            return properties
        }
    }

    private Map buildColumnModel(BeanPropertyAccessor propertyAccessor, Map attrs) {
        CharSequence labelText = resolveLabelText(propertyAccessor, attrs)
        return [
            bean: propertyAccessor.rootBean,
            name: propertyAccessor.pathFromRoot, // To please legacy _table.gsp
            property: propertyAccessor.pathFromRoot,
            type: propertyAccessor.propertyType,
            defaultLabel: labelText, // To please legacy _table.gsp
            label: labelText,
            constraints: propertyAccessor.constraints,
            required: propertyAccessor.required,
        ]
    }

    private Map buildModel(BeanPropertyAccessor propertyAccessor, Map attrs, String encoding = null) {
        Object value = resolveValue(propertyAccessor, attrs, encoding)
        [
            bean: propertyAccessor.rootBean,
            property: propertyAccessor.pathFromRoot,
            type: propertyAccessor.propertyType,
            beanClass: propertyAccessor.entity,
            label: resolveLabelText(propertyAccessor, attrs),
            value: value,
            constraints: propertyAccessor.constraints,
            persistentProperty: propertyAccessor.domainProperty,
            errors: resolveErrorMessages(propertyAccessor),
            required: attrs.containsKey('required') ? toBoolean(attrs.remove('required')) : propertyAccessor.required,
            invalid: attrs.containsKey('invalid') ? toBoolean(attrs.remove('invalid')) : propertyAccessor.invalid,
            prefix: resolvePrefix(attrs.remove('prefix')),
        ]
    }

    /**
     * The part of the model that displaying a value without a template reads. The attributes that
     * {@link #buildModel} takes out are taken out here too, as an embedded bean hands the rest on to its properties.
     */
    private Map buildDefaultDisplayModel(BeanPropertyAccessor propertyAccessor, Map attrs, String encoding) {
        Map model = [
            bean: propertyAccessor.rootBean,
            property: propertyAccessor.pathFromRoot,
            type: propertyAccessor.propertyType,
            value: resolveValue(propertyAccessor, attrs, encoding),
            persistentProperty: propertyAccessor.domainProperty,
        ]
        for (String name : ['label', 'required', 'invalid', 'prefix']) {
            attrs.remove(name)
        }
        model
    }

    private Object resolveValue(BeanPropertyAccessor propertyAccessor, Map attrs, String encoding) {
        Object value = attrs.containsKey('value') ? attrs.remove('value') : propertyAccessor.value
        Object valueDefault = attrs.remove('default')
        if (value instanceof String && encoding) {
            value = codecLookup.lookupEncoder(encoding).encode(value)
        }
        (value instanceof Number || value instanceof Boolean || value) ? value : valueDefault
    }

    private List resolveErrorMessages(BeanPropertyAccessor propertyAccessor) {
        List messages = []
        for (FieldError error : propertyAccessor.errors) {
            String errorMsg = null
            try {
                errorMsg = messageSource.getMessage(error, locale)
            } catch (NoSuchMessageException ignored) {
                // no-op
            }
            // unresolved message codes fallback to the defaultMessage and this should
            // be escaped as it could be an error message with user input
            messages << (errorMsg && errorMsg == error.defaultMessage ? g.message(error: error, encodeAs: 'HTML') : g.message(error: error))
        }
        messages
    }

    private static boolean toBoolean(Object value) {
        value instanceof Boolean ? (Boolean) value : Boolean.parseBoolean(value?.toString())
    }

    private CharSequence renderWidget(BeanPropertyAccessor propertyAccessor, Map model, Map attrs = [:], String widgetFolder, String theme) {
        String widgetTemplateName = formFieldsTemplateService.getTemplateFor('widget')
        Map template = formFieldsTemplateService.findTemplate(propertyAccessor, widgetTemplateName, widgetFolder, theme)
        if (template) {
            renderTemplate(template, model, attrs)
        } else {
            renderDefaultInput(propertyAccessor, model, attrs)
        }
    }

    /**
     * Displays the value of a property with its display widget template, or without one if there is none. The labels
     * and error messages of the model are only resolved for a template.
     */
    private CharSequence renderPropertyDisplay(BeanPropertyAccessor propertyAccessor, Map attrs, String encoding, String widgetFolder, String theme) {
        Map template = findDisplayWidgetTemplate(propertyAccessor, attrs, widgetFolder, theme)
        if (template) {
            renderTemplate(template, buildModel(propertyAccessor, attrs, encoding), attrs)
        } else {
            renderDisplayWithoutTemplate(buildDefaultDisplayModel(propertyAccessor, attrs, encoding), attrs, widgetFolder, theme)
        }
    }

    private CharSequence renderDisplayWidget(Map template, Map model, Map attrs, String widgetFolder, String theme) {
        if (template) {
            renderTemplate(template, model, attrs)
        } else {
            renderDisplayWithoutTemplate(model, attrs, widgetFolder, theme)
        }
    }

    private Map findDisplayWidgetTemplate(BeanPropertyAccessor propertyAccessor, Map attrs, String widgetFolder, String theme) {
        String displayStyle = displayStyleOf(attrs)

        Map template = null
        if (displayStyle) {
            template = formFieldsTemplateService.findTemplate(propertyAccessor, 'displayWidget-' + displayStyle, widgetFolder, theme)
        }
        if (!template) {
            String displayWidgetTemplateName = formFieldsTemplateService.getTemplateFor('displayWidget')
            template = formFieldsTemplateService.findTemplate(propertyAccessor, displayWidgetTemplateName, widgetFolder, theme)
        }
        template
    }

    /**
     * @return the display style that has a template of its own, or null for the default style
     */
    private static String displayStyleOf(Map attrs) {
        String displayStyle = attrs.get(DISPLAY_STYLE)?.toString()
        displayStyle && displayStyle != 'default' ? displayStyle : null
    }

    private CharSequence renderDisplayWithoutTemplate(Map model, Map attrs, String widgetFolder, String theme) {
        Object value = model.value
        value instanceof CharSequence ? (CharSequence) value : renderDefaultDisplay(model, attrs, widgetFolder, theme)
    }

    /**
     * The page variable an attribute names. Only text names one: a bean given as the attribute is never converted to
     * text to look it up, which could load it, or find a variable that happens to have that name.
     */
    private Object resolvePageScopeVariable(Object attributeName) {
        if (!(attributeName instanceof CharSequence)) {
            return null
        }
        String variableName = attributeName.toString()
        if (!variableName) {
            // Tomcat throws NPE if you query pageScope for null/empty values
            return null
        }
        pageScope.variables.get(variableName)
    }

    private BeanAndPrefix resolveBeanAndPrefix(Object beanAttribute, Object prefixAttribute, Map attributes) {
        Map<String, Object> innerAttributes = new LinkedHashMap<String, Object>(attributes)
        innerAttributes.remove('bean')
        innerAttributes.remove('prefix')
        //'except' is a reserved word for the 'all' tag: https://github.com/grails/fields/issues/12
        innerAttributes.remove('except')
        BeanAndPrefix beanAndPrefix = new BeanAndPrefix()
        beanAndPrefix.bean = resolvePageScopeVariable(beanAttribute) ?: beanAttribute
        beanAndPrefix.prefix = (resolvePageScopeVariable(prefixAttribute) ?: prefixAttribute)?.toString()
        beanAndPrefix.innerAttributes = innerAttributes
        beanAndPrefix
    }

    private Object resolveBean(Object beanAttribute) {
        resolvePageScopeVariable(beanAttribute) ?: beanAttribute ?: beanStack.bean
    }

    private String resolvePrefix(Object prefixAttribute) {
        String prefix = (resolvePageScopeVariable(prefixAttribute) ?: prefixAttribute ?: beanStack.prefix)?.toString()
        if (prefix && !prefix.endsWith('.')) {
            prefix = prefix + '.'
        }
        prefix ?: ''
    }

    /**
     * @param bean a bean, the class of one, or the name of its class
     * @return the entity, or null if there is no bean or it is not one of a domain class
     */
    private PersistentEntity resolveDomainClass(Object bean) {
        if (bean == null) {
            return null
        }
        String beanClassName = bean instanceof String ? (String) bean : (bean instanceof Class ? (Class) bean : bean.getClass()).name
        mappingContexts?.findResult { MappingContext mappingContext ->
            mappingContext.getPersistentEntity(beanClassName)
        }
    }

    private List<DomainProperty> resolvePersistentProperties(PersistentEntity domainClass, Map attrs, ExclusionType exclusionType = ExclusionType.Input) {
        List<DomainProperty> properties

        boolean list = exclusionType == ExclusionType.List
        if (attrs.order) {
            List<String> orderBy = getList(attrs.order)
            if (attrs.except) {
                orderBy = orderBy - getList(attrs.except)
            }
            properties = orderBy.collect { String propertyName ->
                fieldsDomainPropertyFactory.build(domainClass.getPropertyByName(propertyName))
            }
        } else {
            if (list) {
                properties = domainModelService.getListOutputProperties(domainClass)
            } else if (exclusionType == ExclusionType.Display) {
                properties = domainModelService.getOutputProperties(domainClass, exclusionsDisplay)
            } else {
                properties = domainModelService.getInputProperties(domainClass, exclusionsInput, true)
            }
            // If 'except' is not set, but 'list' is, exclude 'id', 'dateCreated' and 'lastUpdated' by default
            List<String> blacklist = attrs.containsKey('except') ? getList(attrs.except) : (list ? exclusionsList : [])

            properties.removeAll { DomainProperty property ->
                if (property.name in blacklist) {
                    DisplayType displayType = property.constrained?.displayType
                    // DisplayType.ALL or OUTPUT_ONLY explicitly overrides the blacklist for output views
                    return displayType != DisplayType.ALL && displayType != DisplayType.OUTPUT_ONLY
                }
                false
            }
        }

        return properties
    }

    private static List<String> getList(Object except, List<String> defaultList = []) {
        if (!except) {
            return defaultList
        } else if (except instanceof String) {
            return except.tokenize(',')*.trim()
        } else if (except instanceof Collection) {
            return except as List<String>
        } else {
            throw new IllegalArgumentException('Must either be null, comma separated string or java.util.Collection')
        }
    }

    private boolean hasBody(Closure body) {
        return body && !body.is(GroovyPage.EMPTY_BODY_CLOSURE)
    }

    private CharSequence resolveLabelText(BeanPropertyAccessor propertyAccessor, Map attrs) {
        Object labelText = null
        Object label = attrs.remove('label')
        if (label) {
            labelText = g.message(code: label, default: label)
        }
        if (!labelText && propertyAccessor.labelKeys) {
            labelText = resolveMessage(propertyAccessor.labelKeys, propertyAccessor.defaultLabel)
        }
        if (!labelText) {
            labelText = propertyAccessor.defaultLabel
        }
        return (CharSequence) labelText
    }

    private CharSequence resolveMessage(List<String> keysInPreferenceOrder, String defaultMessage) {
        for (String key : keysInPreferenceOrder) {
            Object message = g.message(code: key, default: null)
            if (message) {
                return (CharSequence) message
            }
        }
        log.trace('i18n missing translation for one of {}', keysInPreferenceOrder)
        defaultMessage
    }

    // MarkupBuilder is driven by the names of the methods called on it
    @CompileDynamic
    private CharSequence renderDefaultField(Map model, Map attrs = [:]) {
        List classes = [attrs['class'] ?: 'fieldcontain']
        if (model.invalid) classes << (attrs.remove('invalidClass') ?: 'error')
        if (model.required) classes << (attrs.remove('requiredClass') ?: 'required')
        attrs['class'] = classes.join(' ').trim()
        Writer writer = new FastStringWriter()
        def mb = new MarkupBuilder(writer)
        mb.setDoubleQuotes(true)
        mb.div(class: attrs['class']) {
            label(class: attrs.labelClass, for: (model.prefix ?: '') + model.property, model.label) {
                if (model.required) {
                    span(class: 'required-indicator', '*')
                }
            }
            if (attrs.divClass) {
                div(class: attrs.divClass) {
                    renderWidget(mkp, model)
                }
            } else {
                renderWidget(mkp, model)
            }
        }
        writer.buffer
    }

    private void renderWidget(MarkupBuilderHelper mkp, Map model) {
        // TODO: encoding information of widget gets lost - don't use MarkupBuilder
        def widget = model.widget
        if (widget != null) {
            mkp.yieldUnescaped(widget)
        }
    }

    private CharSequence renderDefaultInput(Map model, Map attrs = [:]) {
        renderDefaultInput(null, model, attrs)
    }

    private CharSequence renderDefaultInput(BeanPropertyAccessor propertyAccessor, Map model, Map attrs = [:]) {
        Constrained constrained = (Constrained) model.constraints
        Class<?> type = (Class<?>) model.type
        attrs.name = "${model.prefix ?: ''}${model.property}".toString()
        attrs.value = model.value
        if (model.required) attrs.required = '' // TODO: configurable how this gets output? Some people prefer required="required"
        if (model.invalid) attrs.invalid = ''
        if (!isEditable(constrained)) attrs.readonly = ''

        boolean oneToOne = false
        boolean manyToOne = false
        boolean manyToMany = false
        boolean oneToMany = false
        if (model.containsKey('persistentProperty')) {
            if (model.persistentProperty instanceof PersistentProperty) {
                PersistentProperty prop = (PersistentProperty) model.persistentProperty
                oneToOne = prop instanceof OneToOne
                manyToOne = prop instanceof ManyToOne
                manyToMany = prop instanceof ManyToMany
                oneToMany = prop instanceof OneToMany
            }
        }

        // TODO: https://github.com/apache/grails-core/issues/14198
        boolean datePicker = type in DATE_TYPES
        if (!datePicker) {
            attrs.remove('selectDateClass')
        }
        boolean checkBox = type == boolean || type == Boolean
        String checkBoxClass = removeText(attrs, 'checkBoxClass')
        if (checkBox && checkBoxClass) {
            attrs['class'] = checkBoxClass
        }

        if (type == null || type == String) {
            return renderStringInput(model, attrs)
        } else if (checkBox) {
            return (CharSequence) g.checkBox(attrs)
        } else if (type.isPrimitive() || Number.isAssignableFrom(type)) {
            return renderNumericInput(propertyAccessor, model, attrs)
        } else if (type == URL) {
            return (CharSequence) g.field(attrs + [type: 'url'])
        } else if (type.isEnum()) {
            return renderEnumInput(model, attrs)
        } else if (oneToOne || manyToOne || manyToMany) {
            return renderAssociationInput(model, attrs)
        } else if (oneToMany) {
            return renderOneToManyInput(model, attrs)
        } else if (datePicker) {
            return renderDateTimeInput(model, attrs)
        } else if (type == byte[] || type == Byte[] || type == Blob) {
            return (CharSequence) g.field(attrs + [type: 'file'])
        } else if (type == TimeZone || type == Currency || type == Locale) {
            if (!model.required) attrs.noSelection = ['': '']
            if (type == TimeZone) {
                return (CharSequence) g.timeZoneSelect(attrs)
            }
            return (CharSequence) (type == Currency ? g.currencySelect(attrs) : g.localeSelect(attrs))
        } else {
            return null
        }
    }

    private CharSequence renderDateTimeInput(Map model, Map attrs) {
        attrs.precision = model.type == java.sql.Time || model.type == LocalDateTime ? 'minute' : 'day'
        if (!model.required) {
            attrs.noSelection = ['': '']
            attrs.default = 'none'
        }
        return (CharSequence) g.datePicker(attrs)
    }

    private CharSequence renderStringInput(Map model, Map attrs) {
        Constrained constrained = (Constrained) model.constraints

        if (!attrs.type) {
            if (constrained?.inList) {
                attrs.from = constrained.inList
                if (!model.required) {
                    attrs.noSelection = ['': '']
                }
                return (CharSequence) g.select(attrs)
            } else if (constrained?.password) {
                attrs.type = 'password'
                attrs.remove('value')
            } else if (constrained?.email) {
                attrs.type = 'email'
            } else if (constrained?.url) {
                attrs.type = 'url'
            } else {
                attrs.type = 'text'
            }
        }

        if (constrained?.matches) { attrs.pattern = constrained.matches }
        if (constrained?.maxSize) { attrs.maxlength = constrained.maxSize }

        if (constrained?.widget == 'textarea') {
            attrs.remove('type')
            return (CharSequence) g.textArea(attrs)
        }
        return (CharSequence) g.field(attrs)
    }

    private CharSequence renderNumericInput(BeanPropertyAccessor propertyAccessor, Map model, Map attrs) {
        Constrained constrained = (Constrained) model.constraints

        if (!attrs.type && constrained?.inList) {
            attrs.from = constrained.inList
            if (!model.required) attrs.noSelection = ['': '']
            return (CharSequence) g.select(attrs)
        } else if (constrained?.range) {
            attrs.type = attrs.type ?: 'range'
            attrs.min = constrained.range.from
            attrs.max = constrained.range.to
        } else {
            attrs.type = attrs.type ?: getDefaultNumberType(model)
            if (constrained?.scale != null) attrs.step = "0.${'0' * (constrained.scale - 1)}1"
            if (constrained?.min != null) attrs.min = constrained.min
            if (constrained?.max != null) attrs.max = constrained.max
        }

        if (localizeNumbers && propertyAccessor?.value != null) {
            attrs.value = numberFormatter.format(propertyAccessor.value)
        }

        return (CharSequence) g.field(attrs)
    }

    private NumberFormat getNumberFormatter() {
        NumberFormat numberFormat = NumberFormat.getInstance(getLocale())
        // Normalize Unicode minus sign (U+2212) to ASCII hyphen-minus (U+002D)
        // for HTML compatibility (fixes grails-core#15178)
        if (numberFormat instanceof DecimalFormat) {
            DecimalFormatSymbols symbols = ((DecimalFormat) numberFormat).decimalFormatSymbols
            symbols.minusSign = '-' as char
            ((DecimalFormat) numberFormat).decimalFormatSymbols = symbols
        }
        return numberFormat
    }

    private Locale getLocale() {
        def locale
        def request = GrailsWebRequest.lookup()?.request
        if (request instanceof HttpServletRequest) {
            locale = localeResolver?.resolveLocale(request)
        }
        if (locale == null) {
            locale = Locale.default
        }
        return locale
    }

    private String getDefaultNumberType(Map model) {
        Class modelType = (Class) model.type

        def typeName = modelType.simpleName.toLowerCase()
        if (typeName in DECIMAL_TYPES) {
            return 'number decimal'
        } else {
            return 'number'
        }

    }

    private CharSequence renderEnumInput(Map model, Map attrs) {
        Constrained constrained = (Constrained) model.constraints

        if (attrs.value instanceof Enum) {
            attrs.value = ((Enum) attrs.value).name()
        }
        if (!model.required) attrs.noSelection = ['': '']

        List values = constrained?.inList ?: ((Class) model.type).enumConstants.toList()
        attrs.keys = values.collect { Object value -> ((Enum) value).name() }
        attrs.from = values
        return (CharSequence) g.select(attrs)
    }

    @CompileDynamic
    private CharSequence renderAssociationInput(Map model, Map attrs) {
        attrs.id = (model.prefix ?: '') + model.property
        def persistentProperty = model.persistentProperty
        Class referencedPropertyType
        boolean manyToMany = false
        if (persistentProperty instanceof Association) {
            Association prop = ((Association) persistentProperty)
            PersistentEntity entity = prop.getAssociatedEntity()
            if (entity != null) {
                referencedPropertyType = entity.getJavaClass()
            } else if (prop.isBasic()) {
                referencedPropertyType = ((Basic) prop).getComponentType()
            }
            manyToMany = prop instanceof ManyToMany
        }
        attrs.from = null != attrs.from ? attrs.from : referencedPropertyType.list()
        attrs.optionKey = 'id' // TODO: handle alternate id names
        if (manyToMany) {
            attrs.multiple = ''
            attrs.value = model.value*.id
            attrs.name = "${model.prefix ?: ''}${model.property}"
        } else {
            if (!model.required) attrs.noSelection = ['null': '']
            attrs.value = model.value?.id
            attrs.name = "${model.prefix ?: ''}${model.property}.id"
        }
        return (CharSequence) g.select(attrs)
    }

    @CompileDynamic
    private CharSequence renderOneToManyInput(Map model, Map attrs) {
        Writer buffer = new FastStringWriter()
        buffer << '<ul>'
        def persistentProperty = model.persistentProperty
        // The associated domain class, rather than a controller named after it, so each link reaches the
        // controller serving the domain class wherever it is.
        Class associatedClass = null
        def propertyName
        def shortName
        if (persistentProperty instanceof Association) {
            Association prop = ((Association) persistentProperty)
            associatedClass = prop.associatedEntity.javaClass
            propertyName = prop.associatedEntity.decapitalizedName
            shortName = prop.associatedEntity.javaClass.simpleName
        }

        attrs.value.each {
            buffer << '<li>'
            buffer << g.link(resource: associatedClass, action: 'show', id: it.id, it.toString().encodeAsHTML())
            buffer << '</li>'
        }
        buffer << '</ul>'
        def referencedTypeLabel = message(code: "${propertyName}.label", default: shortName)
        def addLabel = g.message(code: 'default.add.label', args: [referencedTypeLabel])
        PersistentEntity beanClass = (PersistentEntity) model.beanClass
        buffer << g.link(resource: associatedClass, action: 'create', params: [("${beanClass.decapitalizedName}.id".toString()): model.bean.id], addLabel)
        buffer.buffer
    }

    private CharSequence renderDefaultDisplay(Map model, Map attrs = [:], String templatesFolder, String theme) {
        Object value = model.value
        if (model.persistentProperty instanceof Association) {
            Association association = (Association) model.persistentProperty
            if (association.embedded) {
                return attrs.get(DISPLAY_STYLE) == 'table' ? encodeAsHtml(value) :
                    displayEmbedded(value, association.associatedEntity, attrs, templatesFolder, theme)
            } else if (association instanceof OneToMany || association instanceof ManyToMany) {
                return displayAssociationList(value, association.associatedEntity)
            } else {
                return displayAssociation(value, association.associatedEntity)
            }
        }

        Object display
        switch (model.type) {
            case Boolean.TYPE:
            case Boolean:
                display = g.formatBoolean(boolean: value)
                break
            case LocalDate:
            case java.sql.Date:
                display = g.formatDate(date: value, type: 'DATE')
                break
            case java.sql.Time:
            case LocalTime:
                display = g.formatDate(date: value, type: 'TIME')
                break
            case Calendar:
            case Date:
            case LocalDateTime:
            case java.sql.Timestamp:
            case Instant:
            case ZonedDateTime:
            case OffsetDateTime:
                display = g.formatDate(date: value, type: 'DATETIME')
                break
            default:
                display = g.fieldValue(bean: model.bean, field: model.property)
        }
        (CharSequence) display
    }

    private CharSequence displayEmbedded(Object bean, PersistentEntity domainClass, Map attrs, String templatesFolder, String theme) {
        FastStringWriter buffer = new FastStringWriter()
        List<DomainProperty> properties = domainModelService.getOutputProperties(domainClass)
        buffer << g.render(template: '/templates/_fields/list', model: [domainClass: domainClass, domainProperties: properties]) { prop ->
            out << raw(renderPropertyDisplay(resolveProperty(bean, nameOf(prop)), attrs, null, templatesFolder, theme))
        }
        buffer.buffer
    }

    private CharSequence displayAssociationList(Object values, PersistentEntity referencedDomainClass) {
        FastStringWriter buffer = new FastStringWriter()
        buffer << '<ul>'
        if (values != null) {
            for (Iterator<?> iterator = InvokerHelper.asIterator(values); iterator.hasNext();) {
                buffer << '<li>'
                buffer << displayAssociation(iterator.next(), referencedDomainClass)
                buffer << '</li>'
            }
        }
        buffer << '</ul>'
        buffer.buffer
    }

    private CharSequence displayAssociation(Object value, PersistentEntity referencedDomainClass) {
        if (value && referencedDomainClass) {
            return (CharSequence) g.link(resource: referencedDomainClass.javaClass, action: 'show', id: InvokerHelper.getProperty(value, 'id'), encodeAsHtml(value))
        }
        value ? value.toString() : null
    }

    private boolean isEditable(Constrained constraints) {
        !constraints || constraints.editable
    }

}
