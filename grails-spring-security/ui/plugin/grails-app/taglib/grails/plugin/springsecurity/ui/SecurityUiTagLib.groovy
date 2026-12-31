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
package grails.plugin.springsecurity.ui

import org.codehaus.groovy.runtime.InvokerHelper

import org.springframework.validation.Errors

import grails.artefact.TagLibrary
import grails.compiler.GrailsCompileStatic
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.validation.Validateable
import org.grails.buffer.GrailsPrintWriter
import org.grails.encoder.CodecLookup
import org.grails.encoder.Encoder
import org.grails.taglib.TagOutput
import org.grails.taglib.encoder.OutputContextLookupHelper
import org.grails.web.servlet.mvc.SynchronizerTokensHolder
import org.grails.web.util.WebUtils

/**
 * @author <a href='mailto:burt@burtbeckwith.com'>Burt Beckwith</a>
 */
@GrailsCompileStatic
class SecurityUiTagLib implements TagLibrary {

    static namespace = 's2ui'

    CodecLookup codecLookup

    /** Dependency injection for the 'uiPropertiesStrategy' bean. */
    PropertiesStrategy uiPropertiesStrategy

    /**
     * @attr paramName REQUIRED the property to search on
     * @attr focus     if true, set the focus to the field at document ready (defaults to true)
     * @attr minLength the minimum number of chars to type before search starts
     */
    def ajaxSearch = { Map attrs ->
        attrs = workingAttributes(attrs)
        String paramName = requiredAttribute(attrs, 'paramName', 'ajaxSearch')
        int minLength = (attrs['minLength'] as Integer) ?: 3

        if (attrs['focus'] != 'false') {
            writeDocumentReady out, "\t\$('#$paramName').focus();"
        }

        String url = createLink('ajaxSearch', null, [paramName: paramName])

        writeDocumentReady out, """\
    (function() {
        var input = document.getElementById('$paramName');
        if (!input) return;
        var list = document.createElement('datalist');
        list.id = '${paramName}_datalist';
        input.setAttribute('list', list.id);
        input.parentNode.appendChild(list);
        input.addEventListener('input', function() {
            var term = input.value;
            if (term.length < $minLength) return;
            fetch('$url&term=' + encodeURIComponent(term), { headers: { Accept: 'application/json' } })
                .then(function(response) { return response.json(); })
                .then(function(items) {
                    list.replaceChildren();
                    (items || []).forEach(function(item) {
                        var option = document.createElement('option');
                        option.value = (item && item.value) || item;
                        list.appendChild(option);
                    });
                });
        });
    })();"""
    }

    /**
     * @attr name             REQUIRED the HTML element name
     * @attr labelCodeDefault the default to display if there's no message for the i18n code
     */
    def checkboxRow = { Map attrs ->
        attrs = workingAttributes(attrs)
        def bean = beanFromModel()
        String name = requiredAttribute(attrs, 'name', 'checkboxRow')
        String labelCodeDefault = attrs['labelCodeDefault']

        boolean invalid = fieldHasErrors(bean, name)

        Map input = [name: name, value: uiPropertiesStrategy.getProperty(bean, name), class: invalid ? 'form-check-input is-invalid' : 'form-check-input']
        addAttributes(input, attrs)
        input.remove('labelCodeDefault')
        def out = getOut()
        out << '\n            <div class="mb-3 form-check">\n                ' << capture('g', 'checkBox', input)
        out << '\n                <label class="form-check-label" for="' << name << '">'
        out << message(code: labelCode(name), default: labelCodeDefault) << '</label>'
        out << '\n                ' << feedbackFor(bean, name, invalid) << '\n            </div>'
    }

    /**
     * @attr name             REQUIRED the HTML element name
     * @attr labelCodeDefault the default to display if there's no message for the i18n code
     */
    def dateFieldRow = { Map attrs ->
        attrs = workingAttributes(attrs)
        def bean = beanFromModel()
        String labelCodeDefault = consumeAttribute(attrs, 'labelCodeDefault')
        String name = requiredAttribute(attrs, 'name', 'dateFieldRow')

        def value = capture('g', 'formatDate', [date: uiPropertiesStrategy.getProperty(bean, name),
                formatName: 'spring.security.ui.dateFormatGsp'])

        boolean invalid = fieldHasErrors(bean, name)

        Map input = [name: name, value: value, maxlength: '20', class: invalid ? 'form-control is-invalid' : 'form-control']
        addAttributes(input, attrs)
        input.remove('labelCodeDefault')
        writeFieldRow(name, name, labelCodeDefault, 'textField', input, feedbackFor(bean, name, invalid))
    }

    /**
     * @attr src REQUIRED the src
     */
    def deferredScript = { Map attrs ->
        attrs = workingAttributes(attrs)
        String src = requiredAttribute(attrs, 'src', 'deferredScript')

        List deferred = (List) request.getAttribute('s2uiDeferredScripts')
        if (deferred == null) {
            deferred = []
            request.setAttribute('s2uiDeferredScripts', deferred)
        }
        deferred.add(src)
    }

    /**
     */
    def deferredScripts = { Map attrs ->
        List deferred = (List) request.getAttribute('s2uiDeferredScripts')
        deferred?.each { out << capture('asset', 'javascript', [src: it]) << '\n' }
        out << capture('asset', 'deferredScripts', [:]).toString().replaceAll('</script><script >', '')
    }

    /**
     */
    def deleteButton = { Map attrs ->
        out << """<button type="button" id="deleteButton" class="btn btn-danger" data-bs-toggle="modal" data-bs-target="#deleteConfirmModal">${message(code: 'spring.security.ui.button.delete.label')}</button>"""
    }

    /**
     * @attr instanceId REQUIRED the id of the domain class instance
     * @attr useToken OPTIONAL
     */
    def deleteButtonForm = { Map attrs ->
        attrs = new LinkedHashMap(attrs)
        boolean useToken = extractFormUseToken(attrs)

        def id = getRequiredAttribute(attrs, 'instanceId', 'deleteButton')

        attrs.action = 'delete'

        out << """
            <form action="${capture('g', 'createLink', attrs)}" method="post" name="deleteForm" id="deleteForm">"""

        writeTokenFields(useToken)

        out << """
                <input type="hidden" name="id" value="$id" />
            </form>
            <div class="modal fade" id="deleteConfirmModal" tabindex="-1" aria-labelledby="deleteConfirmLabel" aria-hidden="true">
                <div class="modal-dialog modal-dialog-centered">
                    <div class="modal-content">
                        <div class="modal-header">
                            <h1 class="modal-title fs-5" id="deleteConfirmLabel">${message(code: 'default.button.delete.confirm.message')}</h1>
                            <button type="button" class="btn-close" data-bs-dismiss="modal" aria-label="${message(code: 'spring.security.ui.button.cancel.label')}"></button>
                        </div>
                        <div class="modal-footer">
                            <button type="button" class="btn btn-secondary" data-bs-dismiss="modal">${message(code: 'spring.security.ui.button.cancel.label')}</button>
                            <button type="button" class="btn btn-danger" id="confirmDelete">${message(code: 'spring.security.ui.button.delete.label')}</button>
                        </div>
                    </div>
                </div>
            </div>"""

        writeDocumentReady out, """
    \$('#confirmDelete').on('click', function() {
        document.forms.deleteForm.submit();
    });"""
    }

    /**
     * Uses the asset:script tag to create a block of deferred code that will be rendered at the end
     * of the body and will be wrapped in a jQuery function that fires when the document is ready.
     */
    def documentReady = { Map attrs, Closure body ->
        writeDocumentReady out, body()
    }

    /**
     * @attr beanName the model name of the domain class or command object instance when not a child
     *                of formContainer or if nonstandard (e.g. command object)
     * @attr class    the CSS class
     * @attr focus    the element to focus on document ready
     * @attr idName   the name of the id property if it's not 'id'
     * @attr type     'save', 'update', 'login' if provided, only when not a child of formContainer
     * @attr useToken 'true' or 'false'.  Set to 'true' to prevent CSRF attacks
     */
    def form = { Map attrs, Closure body ->
        boolean extended = isExtended()
        attrs = workingAttributes(attrs)
        boolean useToken = extended ? extractFormUseToken(attrs) : formUseToken(attrs)
        String type = extended ? extractFormType(attrs) : formType(attrs)
        def bean = extended ? extractFormBean(attrs) : formBean(attrs)
        String cssClass = extended ? extractFormCssClass(attrs) : formCssClass(attrs)
        String idName = attrs['idName']
        def id = extractFormId(bean, idName)
        String name = type + 'Form'
        pageScope.setVariable('s2uiFormName', name)
        String autocomplete = (type == 'login' || type.endsWith('Password')) ? ' autocomplete="off"' : ''
        String link = generateFormLink(type)

        def out = getOut()
        out << '\n            <form action="' << link << '"' << cssClass << ' method="post" name="' << name
        out << '" id="' << name << '"' << autocomplete << '>'

        writeTokenFields(useToken)

        if (type == 'update') {
            out << '\n                ' << capture('g', 'hiddenField', [name: idName ?: 'id', value: id])
            def version = bean == null ? null : InvokerHelper.getProperty(bean, 'version')
            out << '\n                ' << capture('g', 'hiddenField', [name: 'version', value: version])
        }

        out << '\n                ' << body() << '\n            </form>'

        String focus = attrs['focus']
        if (focus) {
            writeDocumentReady out, "\t\$('#$focus').focus();"
        }

        pageScope.setVariable('s2uiBean', null)
        pageScope.setVariable('s2uiBeanType', null)
        pageScope.setVariable('s2uiFormName', null)
        pageScope.setVariable('s2uiFormType', null)
    }

    protected void writeTokenFields(boolean useToken) {
        if (useToken) {
            def tokensHolder = SynchronizerTokensHolder.store(session)
            String uri = WebUtils.getForwardURI(request)
            def out = getOut()
            out << '\n                    ' << capture('g', 'hiddenField',
                    [name: SynchronizerTokensHolder.TOKEN_KEY, value: tokensHolder.generateToken(uri)])
            out << '\n                    ' << capture('g', 'hiddenField', [name: SynchronizerTokensHolder.TOKEN_URI, value: uri])
        }
    }

    protected boolean extractFormUseToken(Map attrs) {
        boolean useToken = formUseToken(attrs)
        attrs.remove('useToken')
        return useToken
    }

    private boolean formUseToken(Map attrs) {
        return attrs['useToken'] as boolean
    }

    protected String generateFormLink(String type) {
        String link
        if (type == 'login') {
            Map apf = (Map) SpringSecurityUtils.securityConfig.apf
            link = request.contextPath + apf.filterProcessesUrl
        } else {
            link = createLink(type)
        }
        return link
    }

    protected Object extractFormId(bean, String idName) {
        def id
        if (bean && !(bean instanceof CommandObject)) {
            // indexed access reaches a getAt(String) of the bean, such as the one of DynamicAttributes
            id = idName ? InvokerHelper.invokeMethod(bean, 'getAt', idName) : InvokerHelper.getProperty(bean, 'id')
        }
        return id
    }

    protected String extractFormCssClass(Map attrs) {
        String cssClass = formCssClass(attrs)
        attrs.remove('class')
        return cssClass
    }

    private String formCssClass(Map attrs) {
        String cssClass = attrs['class'] ?: ''
        if (cssClass) {
            cssClass = """class="$cssClass" """
        }
        return cssClass
    }

    protected Object extractFormBean(Map attrs) {
        def bean = formBean(attrs)
        attrs.remove('beanName')
        return bean
    }

    private Object formBean(Map attrs) {
        def bean
        String beanName = attrs['beanName']
        if (beanName) {
            pageScope.setVariable('s2uiBeanType', beanName)
            bean = pageScope.getVariable(beanName)
            pageScope.setVariable('s2uiBean', bean)
            assert bean
        } else {
            bean = pageScope.getVariable('s2uiBean')
        }
        return bean
    }

    protected String extractFormType(Map attrs) {
        String type = formType(attrs)
        attrs.remove('type')
        return type
    }

    private String formType(Map attrs) {
        String type = attrs['type']
        if (type) {
            pageScope.setVariable('s2uiFormType', type)
        } else {
            type = pageScope.getVariable('s2uiFormType')
        }
        assert type
        return type
    }

    /**
     * @attr type     REQUIRED one of 'save', 'update', 'search', 'register', 'forgotPassword', or 'resetPassword'
     * @attr beanType when type is 'search' this is the bean type, e.g. aclEntry, registrationCode, etc. and when
     *                it's 'save' or 'update' it's the model name for the bean
     * @attr focus    the element to focus on document ready
     * @attr height   ignored (retained for backwards compatibility)
     * @attr width    the max width (defaults to '100%')
     */
    def formContainer = { Map attrs, Closure body ->
        attrs = workingAttributes(attrs)
        String type = requiredAttribute(attrs, 'type', 'formContainer')
        pageScope.setVariable('s2uiFormType', type)
        def bean
        String beanType = attrs['beanType']
        if (beanType) {
            pageScope.setVariable('s2uiBeanType', beanType)
            if (type != 'search') {
                bean = pageScope.getVariable(beanType)
                pageScope.setVariable('s2uiBean', bean)
                assert bean
            }
        }

        String title
        if (type == 'search') {
            title = message(code: 'spring.security.ui.' + beanType + '.search')
        } else if (type == 'forgotPassword' || type == 'register' || type == 'resetPassword' || type == 'securityQuestions') {
            title = message(code: 'spring.security.ui.' + type + '.header')
        } else {
            title = message(code: 'default.' + (type == 'save' ? 'create' : 'edit') + '.label', args: [pageScope.getVariable('entityName')])
        }

        def width = attrs['width'] ?: '100%'

        def out = getOut()
        out << '\n            <div class="card shadow-sm mx-auto mb-4" id="formContainer" style="max-width: ' << width << ';">'
        out << '\n                <div class="card-header">\n                    <h1 class="h5 mb-0">' << title << '</h1>'
        out << '\n                </div>\n                <div class="card-body">\n                ' << body()
        out << '\n                </div>\n            </div>'

        String focus = attrs['focus']
        if (focus) {
            writeDocumentReady out, "\t\$('#$focus').focus();"
        }

        pageScope.setVariable('s2uiBean', null)
        pageScope.setVariable('s2uiBeanType', null)
        pageScope.setVariable('s2uiFormType', null)
    }

    /**
     * @attr bean REQUIRED the domain class instance
     * @attr name REQUIRED the 'params' name to lookup the real property name or the real property name
     */
    def formatBoolean = { Map attrs ->
        attrs = workingAttributes(attrs)
        out << capture('g', 'formatBoolean', [boolean: uiPropertiesStrategy.getProperty(
                requiredAttribute(attrs, 'bean', 'formatBoolean'),
                (String) requiredAttribute(attrs, 'name', 'formatBoolean'))])
    }

    /**
     * @attr elementId   REQUIRED the HTML id
     * @attr messageCode the i18n code for the text
     * @attr text        the button value if there's no messageCode attr
     */
    def linkButton = { Map attrs ->
        attrs = new LinkedHashMap(attrs)

        String text = resolveText(attrs)
        String elementId = getRequiredAttribute(attrs, 'elementId', 'linkButton')

        def out = getOut()
        Encoder html = codecLookup.lookupEncoder('HTML')
        out << '<a href="' << html.encode(capture('g', 'createLink', attrs)) << '" id="' << html.encode(elementId)
        out << '" class="btn btn-outline-secondary" '
        writeRemainingAttributes(out, attrs)
        out << '>' << html.encode(text ?: '') << '</a>'
    }

    /**
     * @attr controller   REQUIRED the controller name
     * @attr itemAction   if present render just a menu item
     * @attr searchOnly   if true omit the item to create (defaults to false)
     * @attr submenu      if true renders items for a parent dropdown with a header (defaults to false)
     */
    def menu = { Map attrs ->
        attrs = workingAttributes(attrs)
        String controller = requiredAttribute(attrs, 'controller', 'submenu')
        String itemAction = attrs['itemAction']

        String messageKey = 'spring.security.ui.menu.' + controller
        if (itemAction) {
            messageKey += '.' + itemAction
        }
        String caption = message(code: messageKey)

        if (itemAction) {
            out << """<li><a class="dropdown-item" href="${createLink(itemAction, controller)}">$caption</a></li>"""
            return
        }

        boolean searchOnly = attrs['searchOnly']
        boolean showList = attrs['showList']
        boolean noSearch = attrs['noSearch']
        boolean submenu = attrs['submenu']

        def items = []
        if (!noSearch) {
            items << """<li><a class="dropdown-item" href="${createLink('search', controller)}">${message(code: 'spring.security.ui.search')}</a></li>"""
        }
        if (showList) {
            items << """<li><a class="dropdown-item" href="${createLink('index', controller)}">${message(code: 'spring.security.ui.list')}</a></li>"""
        }
        if (!searchOnly) {
            items << """<li><a class="dropdown-item" href="${createLink('create', controller)}">${message(code: 'spring.security.ui.create')}</a></li>"""
        }

        if (submenu) {
            // items for a parent dropdown, grouped under a header
            out << """<li><h6 class="dropdown-header">$caption</h6></li>\n"""
            items.each { out << it << '\n' }
        } else {
            out << """<li class="nav-item dropdown">
                <a class="nav-link dropdown-toggle" href="#" role="button" data-bs-toggle="dropdown" aria-expanded="false">$caption</a>
                <ul class="dropdown-menu">\n"""
            items.each { out << it << '\n' }
            out << '</ul>\n</li>\n'
        }
    }

    /**
     * @attr total REQUIRED the total number of results
     */
    def paginate = { Map attrs ->
        attrs = workingAttributes(attrs)
        String summary
        int total = requiredAttribute(attrs, 'total', 'paginationSummary') as int
        if (total == 0) {
            summary = message(code: 'spring.security.ui.search.noResults')
        } else {
            int max = params.int('max')
            int offset = params.int('offset')

            int from = offset + 1
            int to = offset + max
            if (to > total) {
                to = total
            }
            summary = message(code: 'spring.security.ui.search.summary', args: [from, to, total])

            out << """
                <nav class="d-flex justify-content-center gap-2 my-2" aria-label="${message(code: 'spring.security.ui.search')}">
                    ${capture('g', 'paginate', [total: total, params: pageScope.getVariable('queryParams')])}
                </nav>"""
        }

        out << """\n\t\t\t\t\t\t<p id="searchSummary" class="text-center text-body-secondary small">$summary</p>"""
    }

    /**
     * @attr name             REQUIRED the HTML element name
     * @attr id               the DOM id
     * @attr labelCodeDefault the default to display if there's no message for the i18n code
     */
    def passwordFieldRow = { Map attrs ->
        attrs = workingAttributes(attrs)
        def bean = beanFromModel()
        String labelCodeDefault = consumeAttribute(attrs, 'labelCodeDefault')
        String name = requiredAttribute(attrs, 'name', 'passwordFieldRow')

        String id = attrs['id'] ?: name

        boolean invalid = fieldHasErrors(bean, name)

        Map input = [name: name, id: id, value: uiPropertiesStrategy.getProperty(bean, name), class: invalid ? 'form-control is-invalid' : 'form-control']
        addAttributes(input, attrs)
        input.id = id
        input.remove('labelCodeDefault')
        writeFieldRow(id, name, labelCodeDefault, 'passwordField', input, feedbackFor(bean, name, invalid))
    }

    /**
     */
    def required = { Map attrs ->
        // TODO use this
        out << "<span class='text-danger'>*&nbsp;</span>"
    }

    /**
     * @attr colspan ignored (retained for backwards compatibility)
     */
    def searchForm = { Map attrs, Closure body ->
        pageScope.setVariable('s2uiFormName', 'search')

        out << """
            <form action="${createLink('search')}" method="post" name="search" id="search">
                ${body()}
                <button type="submit" id="searchButton" class="btn btn-primary">${message(code: 'spring.security.ui.search')}</button>
            </form>"""

        pageScope.setVariable('s2uiFormName', null)
    }

    /**
     * @attr type        REQUIRED the type
     * @attr captionArgs optional args for the caption i18n code
     * @attr headerCodes the th tag i18n codes, a comma-delimited string
     * @attr items       optional items to loop over each in a tr
     */
    def securityInfoTable = { Map attrs, Closure body ->
        attrs = workingAttributes(attrs)
        String type = requiredAttribute(attrs, 'type', 'securityInfoTable')
        String headerCodes = attrs['headerCodes'] ?: ''
        def items = attrs['items']
        def captionArgs = attrs['captionArgs']

        out << """
            <table class="table table-striped table-hover align-middle">
                <caption class="caption-top">${message(code: 'spring.security.ui.menu.securityInfo.' + type, args: captionArgs)}</caption>"""

        if (headerCodes) {
            out << '''
                <thead>
                    <tr>'''

            for (code in headerCodes.split(',')) {
                out << """
                        <th scope="col">${message(code: 'spring.security.ui.info.' + type + '.header.' + code)}</th>"""
            }

            out << '''
                    </tr>
                </thead>'''
        }

        out << '''
                <tbody>'''

        if (items) {
            items.eachWithIndex { item, int i ->
                out << '''
                    <tr>'''

                out << body(item)

                out << '''
                    </tr>'''
            }
        } else {
            out << body()
        }

        out << '''
                </tbody>
            </table>'''
    }

    /**
     * @attr from             REQUIRED the items used to populate the select
     * @attr name             REQUIRED the HTML element name
     * @attr labelCodeDefault the default to display if there's no message for the i18n code
     * @attr noSelection      displayed when nothing is selected
     * @attr optionKey        the property name to lookup from the items in 'from'
     * @attr optionValue      the option name
     */
    def selectRow = { Map attrs ->
        attrs = workingAttributes(attrs)
        def bean = beanFromModel()
        def from = requiredAttribute(attrs, 'from', 'selectRow')
        String labelCodeDefault = consumeAttribute(attrs, 'labelCodeDefault')
        String name = requiredAttribute(attrs, 'name', 'selectRow')
        def noSelection = attrs['noSelection']
        def optionKey = attrs['optionKey']
        def optionValue = attrs['optionValue']

        def value = uiPropertiesStrategy.getProperty(bean, name)

        def selectAttrs = [name: name, from: from, value: value, noSelection: noSelection,
                           optionKey: optionKey ?: 'id', optionValue: optionValue]

        String fieldName = name
        if (name.endsWith('.id')) {
            fieldName = selectAttrs.id = name[0..-4]
            selectAttrs.value = value == null ? null : InvokerHelper.getProperty(value, 'id')
        }

        boolean invalid = fieldHasErrors(bean, fieldName)
        selectAttrs.class = invalid ? 'form-select is-invalid' : 'form-select'

        writeFieldRow(name, fieldName, labelCodeDefault, 'select', selectAttrs, feedbackFor(bean, fieldName, invalid))
    }

    /**
     * Renders any flash message/error as a Bootstrap alert. Prefer the core
     * <g:flashMessages/> tag; this remains for backwards compatibility and
     * delegates to it.
     */
    def showFlash = { Map attrs ->
        out << capture('g', 'flashMessages', [:])
    }

    /**
     * @attr property     REQUIRED the property name
     * @attr titleDefault REQUIRED the i18n default
     */
    def sortableColumn = { Map attrs ->
        attrs = workingAttributes(attrs)
        String property = requiredAttribute(attrs, 'property', 'sortableColumn')

        String titleCode = property
        int indexDot = titleCode.lastIndexOf('.')
        if (indexDot != -1) {
            titleCode = titleCode[0..indexDot - 1]
        }
        titleCode = controllerName + '.' + titleCode + '.label'
        String titleDefault = requiredAttribute(attrs, 'titleDefault', 'sortableColumn')

        out << capture('g', 'sortableColumn', [property: property, params: pageScope.getVariable('queryParams'),
                title: message(code: titleCode, default: titleDefault)])
    }

    /**
     * @attr src REQUIRED the src
     */
    def stylesheet = { Map attrs ->
        attrs = workingAttributes(attrs)
        String src = requiredAttribute(attrs, 'src', 'stylesheet')

        def sb = new StringBuilder('\n')
        capture('asset', 'stylesheet', [src: src]).toString().eachLine { if (it.trim()) sb << '\t\t' << it.trim() << '\n' }
        out << sb
    }

    /**
     * @attr elementId   the HTML id (optional if the formName is 'saveForm')
     * @attr messageCode the i18n code for the text (optional if the formName is 'saveForm' or 'updateForm')
     * @attr text        the button text if there's no messageCode attr
     */
    def submitButton = { Map attrs ->
        attrs = new LinkedHashMap(attrs)

        String elementId = attrs.remove('elementId')
        String text = resolveText(attrs)
        String formName = pageScope.getVariable('s2uiFormName')

        if (!elementId) {
            if (formName == 'saveForm') {
                elementId = 'create'
            } else if (formName == 'updateForm') {
                elementId = 'update'
            } else {
                throwTagError("Tag [$namespace:submitButton] is missing required attribute [elementId]")
            }
            if (!text) {
                if (formName == 'saveForm') {
                    text = message(code: 'default.button.create.label')
                } else if (formName == 'updateForm') {
                    text = message(code: 'default.button.update.label')
                } else {
                    throwTagError("Tag [$namespace:submitButton] is missing required attribute [messageCode or text]")
                }
            }
        }

        def out = getOut()
        Encoder html = codecLookup.lookupEncoder('HTML')
        out << '<button type="submit" id="' << html.encode(elementId) << '" class="btn btn-primary" '
        writeRemainingAttributes(out, attrs)
        out << '>' << html.encode(text ?: '') << '</button>'
    }

    /**
     * @attr name   REQUIRED the name
     * @attr height ignored (retained for backwards compatibility)
     */
    def tab = { Map attrs, Closure body ->
        attrs = workingAttributes(attrs)
        String name = requiredAttribute(attrs, 'name', 'tab')
        String active = ''
        if (pageScope.getVariable('_s2uiTabFirst') == null || pageScope.getVariable('_s2uiTabFirst')) {
            active = ' show active'
            pageScope.setVariable('_s2uiTabFirst', false)
        }

        out << """
            <div class="tab-pane fade$active" id="tab-$name" role="tabpanel">
                ${body()}
            </div>"""
    }

    /**
     * @attr data      REQUIRED a list of maps with data to build the tabs
     * @attr elementId REQUIRED the HTML id
     * @attr height    ignored (retained for backwards compatibility)
     */
    def tabs = { Map attrs, Closure body ->
        attrs = workingAttributes(attrs)
        def id = requiredAttribute(attrs, 'elementId', 'tabs')
        def data = requiredAttribute(attrs, 'data', 'tabs')
        def out = getOut()
        out << """<ul class="nav nav-tabs" id="$id" role="tablist">\n"""
        data.eachWithIndex { element, int i ->
            String active = i == 0 ? ' active' : ''
            String selected = i == 0 ? 'true' : 'false'
            // reads a map entry or a bean property
            def name = InvokerHelper.getProperty(element, 'name')
            def label = InvokerHelper.getProperty(element, 'message')
            out << """\t<li class="nav-item" role="presentation"><button class="nav-link$active" id="tab-$name-tab" data-bs-toggle="tab" data-bs-target="#tab-$name" type="button" role="tab" aria-controls="tab-$name" aria-selected="$selected">$label</button></li>\n"""
        }
        out << '</ul>\n'

        pageScope.setVariable('_s2uiTabFirst', true)
        out << '<div class="tab-content pt-3">\n'
        out << body()
        out << '</div>\n'
        pageScope.setVariable('_s2uiTabFirst', null)
    }

    def cmdValidationFields = { Map attrs ->
        def outtxt = new StringBuilder()
        def validations = attrs['myfields']
        def validationItems = attrs['validations'] ?: []
        def user = attrs['user']
        def validationUserLookUpProperty = attrs['validationUserLookUpProperty']
        def instance = grailsApplication.getClassForName((String) attrs['domainClassName'])
        if (instance != null) {
            def myInstance = InvokerHelper.invokeStaticMethod(instance, 'findWhere', [(validationUserLookUpProperty): user])
            if (myInstance != null) {
                validations?.eachWithIndex { it, idx ->
                    String label = ''
                    String name = InvokerHelper.getProperty(it, 'prop')
                    def labelDomain = InvokerHelper.getProperty(it, 'labelDomain')
                    if (labelDomain) {
                        label = uiPropertiesStrategy.getProperty(myInstance, (String) labelDomain)
                    } else {
                        label = message(code: InvokerHelper.getProperty(it, 'labelMessage'),
                                defaul: "${InvokerHelper.getProperty(it, 'domain')} $name")
                    }

                    def validation = InvokerHelper.invokeMethod(validationItems, 'getAt', idx)
                    outtxt.append(capture(getTaglibNamespace(), 'textFieldRow', [
                            value: validation == null ? null : InvokerHelper.getProperty(validation, 'valueTxt'),
                            errorMsg: validation == null ? null : InvokerHelper.getProperty(validation, 'errorMsg'),
                            size: 25, labelCodeDefault: label, name: name, useBean: false]))
                }
            } else {
                outtxt.append('<div>').append(message(code: 'spring.security.ui.securityQuestion.MissingQuestions')).append('</div>')
            }
        }
        out << outtxt
    }

    /**
     * @attr name             REQUIRED the HTML element name
     * @attr labelCodeDefault the default to display if there's no message for the i18n code
     */
    def textFieldRow = { Map attrs ->
        attrs = workingAttributes(attrs)
        def flag = consumeAttribute(attrs, 'useBean')
        boolean useBean = true
        if (flag instanceof Boolean || (flag instanceof String && flag)) {
            useBean = Boolean.parseBoolean(flag.toString())
        }
        String labelCodeDefault = consumeAttribute(attrs, 'labelCodeDefault')
        String name
        def value
        def bean = beanFromModel()
        def errors = ''
        if (useBean) {
            name = requiredAttribute(attrs, 'name', 'textFieldRow')
            value = uiPropertiesStrategy.getProperty(bean, name)
        } else {
            name = consumeAttribute(attrs, 'name')
            value = attrs['value'] ?: ''
            errors = attrs['errorMsg'] ?: ''
        }
        Map textFieldAttrs = [name: name, value: value]
        addAttributes(textFieldAttrs, attrs)
        textFieldAttrs.remove('useBean')
        textFieldAttrs.remove('labelCodeDefault')
        if (!useBean) {
            textFieldAttrs.value = value
            textFieldAttrs.remove('errorMsg')
        }

        String fieldName = name
        if (name.endsWith('.id')) {
            fieldName = textFieldAttrs.id = name[0..-4]
            textFieldAttrs.value = value == null ? null : InvokerHelper.getProperty(value, 'id')
        }

        boolean invalid = useBean ? fieldHasErrors(bean, fieldName) : errors as boolean
        textFieldAttrs.class = invalid ? 'form-control is-invalid' : 'form-control'

        String feedback = useBean
                ? feedbackFor(bean, fieldName, invalid)
                : "<div class='invalid-feedback d-block'>" + errors + '</div>'
        writeFieldRow(name, name, labelCodeDefault, 'textField', textFieldAttrs, feedback)
    }

    /**
     * @attr messageCode           REQUIRED the i18n message code
     * @attr entityNameMessageCode the i18n message code for the 'entityName'
     * @attr entityNameDefault     the i18n default value for the 'entityName'
     */
    def title = { Map attrs ->
        attrs = workingAttributes(attrs)
        String messageCode = requiredAttribute(attrs, 'messageCode', 'title')
        String entityNameMessageCode = attrs['entityNameMessageCode']
        String entityNameDefault = attrs['entityNameDefault']

        def args
        if (entityNameMessageCode) {
            String entityName = message(code: entityNameMessageCode, default: entityNameDefault)
            args = [entityName]
            pageScope.setVariable('entityName', entityName)
        }

        // A literal <title> in GSP source is rewritten by the compile-time
        // preprocessor into grailsLayout:wrapTitleTag/captureTitle so layouts
        // can read it through g:layoutTitle; a taglib-emitted <title> bypasses
        // that capture, so invoke the same tags directly.
        String titleText = message(code: messageCode, args: args)
        out << capture('grailsLayout', 'wrapTitleTag', [:], { ->
            capture('grailsLayout', 'captureTitle', [:], { -> titleText })
        })
    }

    private void writeFieldRow(String id, String property, String labelDefault, String tag, Map input, String feedback) {
        def out = getOut()
        out << '\n            <div class="mb-3">\n                <label class="form-label" for="' << id << '">'
        out << message(code: labelCode(property), default: labelDefault) << '</label>'
        out << '\n                ' << capture('g', tag, input)
        out << '\n                ' << feedback << '\n            </div>'
    }

    /**
     * The protected methods which consume an attribute remove it, so that a subclass can pass the
     * remaining ones on. The tags of this class only read their attributes, which saves copying them
     * first, unless a subclass may have overridden those methods.
     */
    private boolean isExtended() {
        getClass() != SecurityUiTagLib
    }

    /**
     * The attributes a tag works on. A subclass gets one copy which every method called by the tag
     * shares, so that what an overridden method consumes is not rendered by the rest of the tag.
     */
    private Map workingAttributes(Map attrs) {
        isExtended() ? new LinkedHashMap(attrs) : attrs
    }

    /** Reads an optional attribute which an overridden method called later on must not see. */
    private Object consumeAttribute(Map attrs, String name) {
        isExtended() ? attrs.remove(name) : attrs[name]
    }

    /**
     * Adds the working attributes of a tag to those of its input. A name which an overridden method
     * leaves in the attributes wins over the one it returned. The tags of this class never consume the
     * name, so that they keep the one they resolved.
     */
    private void addAttributes(Map input, Map attrs) {
        def name = input.name
        input.putAll(attrs)
        if (!isExtended()) {
            input.name = name
        }
    }

    /** Expects the working attributes of the tag, from which a subclass may consume its own. */
    private Object requiredAttribute(Map attrs, String name, String tagName) {
        if (isExtended()) {
            return getRequiredAttribute(attrs, name, tagName)
        }
        checkRequiredAttribute(attrs, name, tagName)
        attrs[name]
    }

    private void checkRequiredAttribute(Map attrs, String name, String tagName) {
        if (!attrs.containsKey(name)) {
            throwTagError("Tag [$namespace:$tagName] is missing required attribute [$name]")
        }
    }

    protected getRequiredAttribute(attrs, String name, String tagName) {
        Map attributes = (Map) attrs
        checkRequiredAttribute(attributes, name, tagName)
        attributes.remove(name)
    }

    protected String resolveText(attrs) {
        Map attributes = (Map) attrs
        String messageCode = attributes.remove('messageCode')
        messageCode ? message(code: messageCode) : attributes.remove('text')
    }

    protected void writeDocumentReady(writer, javascript) {
        // DOMContentLoaded fires after the host layout's classic end-of-body
        // scripts (jQuery included), so plugin pages rendered through a host
        // layout can rely on jQuery inside the callback regardless of where
        // this inline script lands in the document.
        write(writer, capture('asset', 'script', [:]) { ->
            """
document.addEventListener('DOMContentLoaded', function() {
$javascript
});\n"""
        })
    }

    private static void write(Object target, Object value) {
        if (target instanceof GrailsPrintWriter) {
            ((GrailsPrintWriter) target) << value
        } else {
            InvokerHelper.invokeMethod(target, 'leftShift', value)
        }
    }

    private Object capture(String ns, String tag, Map attributes, Closure body = null) {
        TagOutput.captureTagOutput(tagLibraryLookup, ns, tag, attributes, body, OutputContextLookupHelper.lookupOutputContext())
    }

    private String message(Map attributes) {
        capture('g', 'message', attributes).toString()
    }

    protected void writeRemainingAttributes(writer, attrs) {
        Encoder html = codecLookup.lookupEncoder('HTML')
        for (entry in ((Map) attrs).entrySet()) {
            write(writer, ' ')
            write(writer, html.encode(entry.key.toString()))
            write(writer, '="')
            write(writer, html.encode(entry.value.toString()))
            write(writer, '" ')
        }
    }

    protected String createLink(String action, String controller = controllerName, Map params = null) {
        capture('g', 'createLink', [action: action, controller: controller, params: params]).toString()
    }

    protected boolean fieldHasErrors(bean, String field) {
        if (bean instanceof Validateable) {
            return bean.errors?.hasFieldErrors(field) ?: false
        }
        if (bean == null || !InvokerHelper.getMetaClass(bean).hasProperty(bean, 'errors')) {
            return false
        }
        def errors = InvokerHelper.getProperty(bean, 'errors')
        if (errors instanceof Errors) {
            return errors.hasFieldErrors(field)
        }
        return errors != null && InvokerHelper.invokeMethod(errors, 'hasFieldErrors', field) as boolean
    }

    private String feedbackFor(Object bean, String field, boolean invalid) {
        // A subclass may have feedback for a valid field too, and eachError also accepts an Errors
        // instance directly, without a bean.errors property.
        return invalid || isExtended() || bean instanceof Errors ? fieldErrors(bean, field) : ''
    }

    protected String fieldErrors(bean, field) {
        if (!bean) {
            return ''
        }
        def sb = new StringBuilder()
        capture('g', 'eachError', [bean: bean, field: field]) { error ->
            sb.append("<div class='invalid-feedback d-block'>")
                    .append(message(error: error, encodeAs: 'HTML')).append('</div>')
        }
        sb.toString()
    }

    protected beanFromModel() {
        def bean = pageScope.getVariable('s2uiBean')
        assert bean
        bean
    }

    protected String labelCode(String propertyName) {
        String beanType = pageScope.getVariable('s2uiBeanType')
        assert beanType
        beanType + '.' + propertyName + '.label'
    }
}
