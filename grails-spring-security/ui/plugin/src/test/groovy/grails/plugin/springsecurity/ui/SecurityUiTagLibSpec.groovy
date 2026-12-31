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

import grails.artefact.TagLibrary
import grails.compiler.GrailsCompileStatic
import grails.gsp.TagLib
import grails.plugin.springsecurity.SpringSecurityUtils
import grails.plugin.springsecurity.ui.strategy.PropertiesStrategy
import grails.testing.web.taglib.TagLibUnitTest
import org.grails.datastore.gorm.schemaless.DynamicAttributes
import org.grails.plugins.web.DefaultGrailsTagDateHelper
import org.grails.plugins.web.taglib.FormatTagLib
import org.grails.plugins.web.taglib.GrailsLayoutTagLib
import org.grails.taglib.GrailsTagException
import spock.lang.Specification

class SecurityUiTagLibSpec extends Specification implements TagLibUnitTest<SecurityUiTagLib> {

    private static final Map ANSWER_1 = [prop: 'answer1', labelDomain: 'question1']
    private static final Map ANSWER_2 = [prop: 'answer2', labelMessage: 'question2', domain: 'profile']
    private static final Map REX = [valueTxt: 'Rex', errorMsg: 'Wrong']

    void 'submitButton encodes the element id, text and passed-through attributes'() {
        when: 'markup-sensitive values reach the tag, as a careless caller could pass them'
        String output = applyTemplate(
                '<s2ui:submitButton elementId="${eid}" text="${txt}" data-extra="${extra}"/>',
                [eid: 'x"&y', txt: '<b>bold</b>', extra: 'a"b'])

        then:
        output == '<button type="submit" id="x&quot;&amp;y" class="btn btn-primary"  data-extra="a&quot;b" >&lt;b&gt;bold&lt;/b&gt;</button>'
    }

    void 'linkButton encodes the element id, text and passed-through attributes'() {
        when:
        String output = applyTemplate(
                '<s2ui:linkButton elementId="${eid}" text="${txt}" controller="user" action="search" data-extra="${extra}"/>',
                [eid: 'x"y', txt: '<i>t</i>', extra: '1"2'])

        then:
        output.contains('<a href="')
        output.contains('id="x&quot;y"')
        output.contains('&lt;i&gt;t&lt;/i&gt;')
        output.contains('data-extra="1&quot;2"')
        !output.contains('<i>t</i>')
    }

    void 'forgot password form renders escaped values and field errors'() {
        given:
        def command = new ForgotPasswordCommand(username: 'a&b')
        command.errors.rejectValue('username', 'invalid', 'Bad <name>')
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'username') >> command.username
        }

        when:
        String output = applyTemplate('<s2ui:formContainer type="forgotPassword" width="40rem">' +
                '<s2ui:form beanName="forgotPasswordCommand">' +
                '<s2ui:textFieldRow name="username" labelCodeDefault="Username" maxlength="32"/>' +
                '<s2ui:submitButton elementId="submit" text="Send"/>' +
                '</s2ui:form></s2ui:formContainer>', [forgotPasswordCommand: command])

        then:
        output == '\n            <div class="card shadow-sm mx-auto mb-4" id="formContainer" style="max-width: 40rem;">' +
                '\n                <div class="card-header">' +
                '\n                    <h1 class="h5 mb-0">spring.security.ui.forgotPassword.header</h1>' +
                '\n                </div>' +
                '\n                <div class="card-body">' +
                '\n                ' +
                '\n            <form action="/test/forgotPassword" method="post" name="forgotPasswordForm" id="forgotPasswordForm" autocomplete="off">' +
                '\n                ' +
                '\n            <div class="mb-3">' +
                '\n                <label class="form-label" for="username">Username</label>' +
                '\n                <input type="text" name="username" value="a&amp;b" maxlength="32" class="form-control is-invalid" id="username" />' +
                '\n                <div class=\'invalid-feedback d-block\'>Bad &lt;name&gt;</div>' +
                '\n            </div><button type="submit" id="submit" class="btn btn-primary" >Send</button>' +
                '\n            </form>' +
                '\n                </div>' +
                '\n            </div>'
    }

    void 'field rows render custom ids, checked values and validation feedback'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'enabled') >> true
            getProperty(command, 'password') >> 'a&b'
        }

        when:
        String output = applyTemplate('<s2ui:form type="save" beanName="user">' +
                '<s2ui:passwordFieldRow name="password" id="pw" autocomplete="off"/>' +
                '<s2ui:checkboxRow name="enabled" labelCodeDefault="Enabled"/>' +
                '<s2ui:textFieldRow name="answer" useBean="false" value="test" errorMsg="Missing"/>' +
                '<s2ui:submitButton/></s2ui:form>', [user: command])

        then:
        output == '\n            <form action="/test/save" method="post" name="saveForm" id="saveForm">' +
                '\n                ' +
                '\n            <div class="mb-3">' +
                '\n                <label class="form-label" for="pw"></label>' +
                '\n                <input type="password" name="password" id="pw" value="a&amp;b" class="form-control" autocomplete="off" />' +
                '\n                ' +
                '\n            </div>' +
                '\n            <div class="mb-3 form-check">' +
                '\n                <input type="hidden" name="_enabled" /><input type="checkbox" name="enabled" checked="checked" class="form-check-input" id="enabled"  />' +
                '\n                <label class="form-check-label" for="enabled">Enabled</label>' +
                '\n                ' +
                '\n            </div>' +
                '\n            <div class="mb-3">' +
                '\n                <label class="form-label" for="answer"></label>' +
                '\n                <input type="text" name="answer" value="test" class="form-control is-invalid" id="answer" />' +
                '\n                <div class=\'invalid-feedback d-block\'>Missing</div>' +
                '\n            </div><button type="submit" id="create" class="btn btn-primary" >default.button.create.label</button>' +
                '\n            </form>'
    }

    void 'login uses the configured processing URL and preserves the translated submit label'() {
        given:
        SpringSecurityUtils.setSecurityConfig([apf: [filterProcessesUrl: '/authenticate']] as ConfigObject)
        request.contextPath = '/app'
        messageSource.addMessage('login.submit', request.locale, 'Log in & go')

        expect:
        applyTemplate('<s2ui:form type="login"><s2ui:submitButton elementId="loginButton" messageCode="login.submit"/></s2ui:form>') ==
                '\n            <form action="/app/authenticate" method="post" name="loginForm" id="loginForm" autocomplete="off">' +
                '\n                <button type="submit" id="loginButton" class="btn btn-primary" >Log in & go</button>' +
                '\n            </form>'

        cleanup:
        SpringSecurityUtils.resetSecurityConfig()
    }

    void 'update forms include token, custom identifier and version before the body'() {
        given:
        request.requestURI = '/test/edit'

        when:
        String output = applyTemplate('<s2ui:form type="update" beanName="record" idName="key" useToken="true">' +
                '<s2ui:submitButton/></s2ui:form>', [record: [key: 42, version: 3]])

        then:
        output.contains('name="SYNCHRONIZER_TOKEN"')
        output.contains('name="SYNCHRONIZER_URI" value="/test/edit"')
        output.contains('name="key" value="42"')
        output.contains('name="version" value="3"')
        output.contains('id="update"')
        output.indexOf('name="version"') < output.indexOf('id="update"')
    }

    void 'title uses the layout tags and tabs activate only the first pane'() {
        given:
        mockTagLib(GrailsLayoutTagLib)
        messageSource.addMessage('edit.title', request.locale, 'Edit {0}')

        when:
        String output = applyTemplate('<s2ui:title messageCode="edit.title" entityNameMessageCode="account" entityNameDefault="Account"/>' +
                '<s2ui:tabs elementId="tabs" data="${tabs}"><s2ui:tab name="one">A</s2ui:tab><s2ui:tab name="two">B</s2ui:tab></s2ui:tabs>',
                [tabs: [[name: 'one', message: 'First'], [name: 'two', message: 'Second']]])

        then:
        output.startsWith('<title>Edit Account</title>')
        output.contains('aria-selected="true">First</button>')
        output.contains('aria-selected="false">Second</button>')
        output.contains('class="tab-pane fade show active" id="tab-one"')
        output.contains('class="tab-pane fade" id="tab-two"')
    }

    void 'association fields use the related id and date rows use the configured pattern'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockTagLib(FormatTagLib).grailsTagDateHelper = new DefaultGrailsTagDateHelper()
        def role = [id: 42, title: 'Reader']
        messageSource.addMessage('spring.security.ui.dateFormatGsp', request.locale, 'yyyy')
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'role.id') >> role
            getProperty(command, 'lastUsed') >> new Date(1000000000)
            getProperty(command, 'enabled') >> true
        }

        when:
        String output = applyTemplate('<s2ui:form type="save" beanName="user">' +
                '<s2ui:selectRow name="role.id" from="${roles}" optionValue="title" labelCodeDefault="Role"/>' +
                '<s2ui:textFieldRow name="role.id"/><s2ui:dateFieldRow name="lastUsed"/>' +
                '<s2ui:formatBoolean name="enabled" bean="${user}"/></s2ui:form>', [user: command, roles: [role]])

        then:
        output.contains('value="42" selected="selected" >Reader</option>')
        output.contains('name="role.id" value="42" id="role"')
        output.contains('name="lastUsed" value="1970" maxlength="20"')
        output.contains('True')
    }

    void 'asset tags receive the form focus script and queued scripts in order'() {
        given:
        mockTagLib(TestAssetTagLib)

        when:
        String output = applyTemplate('<s2ui:deferredScript src="one.js"/><s2ui:deferredScript src="two.js"/>' +
                '<s2ui:form type="save" focus="username">body</s2ui:form><s2ui:deferredScripts/>' +
                '<s2ui:stylesheet src="site.css"/>')

        then:
        output.contains("document.addEventListener('DOMContentLoaded', function() {")
        output.contains("\t\$('#username').focus();")
        output.endsWith('one.js\ntwo.js\nready\n\t\tsite.css\n')
    }

    void 'delete form posts the instance id and ajax search honors the minimum length and focus option'() {
        given:
        mockTagLib(TestAssetTagLib)

        when:
        String output = applyTemplate('<s2ui:deleteButton/><s2ui:deleteButtonForm instanceId="42" controller="role"/>' +
                '<s2ui:ajaxSearch paramName="authority" minLength="5" focus="false"/>' +
                '<s2ui:documentReady>initialize();</s2ui:documentReady>')

        then:
        output.contains('data-bs-target="#deleteConfirmModal"')
        output.contains('<form action="/role/delete" method="post" name="deleteForm"')
        output.contains('name="id" value="42"')
        output.contains('document.forms.deleteForm.submit();')
        output.contains("document.getElementById('authority')")
        output.contains('term.length < 5')
        !output.contains('.focus()')
        output.contains('initialize();')
    }

    void 'search results keep sortable links, pagination and a single escaped flash message'() {
        given:
        flash.message = 'Saved <role>'
        params.max = '10'
        params.offset = '0'

        when:
        String output = applyTemplate('<s2ui:showFlash/><s2ui:showFlash/>' +
                '<s2ui:sortableColumn property="role.name" titleDefault="Role"/><s2ui:paginate total="15"/>',
                [queryParams: [max: 10]])

        then:
        output.count('Saved &lt;role&gt;') == 1
        output.contains('sort=role.name')
        output.contains('>Role</a>')
        output.contains('offset=10')
        output.contains('spring.security.ui.search.summary')
    }

    void 'menu, search and table tags render links, labels and row bodies in order'() {
        when:
        String output = applyTemplate('<s2ui:menu controller="role" showList="true" submenu="true"/>' +
                '<s2ui:searchForm><s2ui:required/></s2ui:searchForm><s2ui:paginate total="0"/>' +
                '<s2ui:securityInfoTable type="roles" headerCodes="id,name" items="${rows}"><td>${it}</td></s2ui:securityInfoTable>',
                [rows: ['A', 'B']])

        then:
        output.contains('<h6 class="dropdown-header">spring.security.ui.menu.role</h6>')
        output.contains('href="/role/search"')
        output.contains('href="/role/index"')
        output.contains('href="/role/create"')
        output.contains("<span class='text-danger'>*&nbsp;</span>")
        output.contains('spring.security.ui.search.noResults')
        output.contains('spring.security.ui.info.roles.header.name')
        output.contains('<td>A</td>')
        output.indexOf('<td>B</td>') > output.indexOf('<td>A</td>')
    }

    void 'a subclass writes the attributes left after consuming its own'() {
        given:
        mockSubclass(ExtendedSecurityUiTagLib)

        expect:
        applyTemplate('<ext:panel title="T" useToken="true" type="save" beanName="user" class="wide" data-extra="${extra}" data-none="${none}"/>',
                [user: [id: 1], extra: 'a"b', none: null]) ==
                'T|true|save|[id:1]|class="wide" | data-extra="a&quot;b"  data-none="null" '
    }

    void 'a subclass is told about a missing required attribute'() {
        given:
        mockSubclass(ExtendedSecurityUiTagLib)

        when:
        applyTemplate('<ext:panel type="save"/>')

        then:
        def e = thrown(GrailsTagException)
        e.message.contains('Tag [s2ui:panel] is missing required attribute [title]')
    }

    void 'a subclass writes scripts and attributes to a writer of its own'() {
        given:
        mockTagLib(TestAssetTagLib)
        mockSubclass(ExtendedSecurityUiTagLib)

        expect:
        applyTemplate('<ext:buffered data-extra="a&b"/>') ==
                "[\ndocument.addEventListener('DOMContentLoaded', function() {\ninit();\n});\n data-extra=\"a&amp;b\" ]"
    }

    void 'the inherited tags use the methods a subclass overrides'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockTagLib(TestAssetTagLib)
        mockSubclass(OverridingSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'custom.username') >> command.username
        }

        when:
        String output = applyTemplate('<custom:form type="save" beanName="user" class="wide" focus="username">' +
                '<custom:textFieldRow name="username"/></custom:form>' +
                '<custom:linkButton elementId="link" text="Go" controller="user" data-extra="1"/>', [user: command])

        then:
        output.contains('<form action="/test/customSave" class="custom wide" method="post" name="customSaveForm"')
        output.contains('name="custom.username" value="anna"')
        output.contains("<script>\t\$('#username').focus();</script>")
        output.contains('id="custom.link" class="btn btn-outline-secondary" [data-extra]>Go</a>')
    }

    void 'field rows accept errors that are not Spring errors'() {
        given:
        def bean = new StubBean(errors: new StubErrors(fields: ['username']))
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(bean, _) >> 'value'
        }

        when:
        String output = applyTemplate('<s2ui:form type="save" beanName="user">' +
                '<s2ui:textFieldRow name="username"/><s2ui:textFieldRow name="email"/></s2ui:form>', [user: bean])

        then:
        output.contains('name="username" value="value" class="form-control is-invalid"')
        output.contains('name="email" value="value" class="form-control"')
    }

    void 'a bean without errors has valid fields'() {
        given:
        def bean = new StubBean()
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(bean, _) >> 'value'
        }

        expect:
        applyTemplate('<s2ui:form type="save" beanName="user"><s2ui:textFieldRow name="username"/></s2ui:form>', [user: bean])
                .contains('name="username" value="value" class="form-control"')
    }

    void 'tabs accept #type'() {
        when:
        String output = applyTemplate('<s2ui:tabs elementId="tabs" data="${tabs}"/>', [tabs: tabs])

        then:
        output.contains('id="tab-one-tab" data-bs-toggle="tab" data-bs-target="#tab-one" type="button" role="tab" ' +
                'aria-controls="tab-one" aria-selected="true">First</button>')
        output.contains('id="tab-two-tab" data-bs-toggle="tab" data-bs-target="#tab-two" type="button" role="tab" ' +
                'aria-controls="tab-two" aria-selected="false">Second</button>')

        where:
        type                | tabs
        'a set of maps'     | [[name: 'one', message: 'First'], [name: 'two', message: 'Second']] as LinkedHashSet
        'a set of objects'  | [new TabInfo(name: 'one', message: 'First'), new TabInfo(name: 'two', message: 'Second')] as LinkedHashSet
        'a list of objects' | [new TabInfo(name: 'one', message: 'First'), new TabInfo(name: 'two', message: 'Second')]
        'an array'          | [new TabInfo(name: 'one', message: 'First'), new TabInfo(name: 'two', message: 'Second')] as TabInfo[]
    }

    void 'validation fields accept #type'() {
        given:
        tagLib.uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(_ as StubProfile, 'question1') >> 'First pet?'
        }
        grailsApplication.addToLoaded(StubProfile)

        when:
        String output = applyTemplate('<s2ui:form type="save" beanName="user"><s2ui:cmdValidationFields myfields="${fields}" ' +
                'validations="${validations}" user="anna" validationUserLookUpProperty="user" domainClassName="${domain}"/></s2ui:form>',
                [user: new StubBean(), fields: fields, validations: validations, domain: StubProfile.name])

        then:
        output.contains('>First pet?</label>')
        output.contains('name="answer1" value="Rex" size="25" class="form-control is-invalid"')
        output.contains("<div class='invalid-feedback d-block'>Wrong</div>")
        output.contains('name="answer2" value="" size="25" class="form-control"')

        where:
        type      | fields                                             | validations
        'maps'    | [ANSWER_1, ANSWER_2]                               | [REX]
        'sets'    | [ANSWER_1, ANSWER_2] as LinkedHashSet              | [REX] as LinkedHashSet
        'objects' | [new FieldInfo(ANSWER_1), new FieldInfo(ANSWER_2)] | [new ValidationInfo(REX)]
    }

    void 'update forms read a custom identifier by index from #type'() {
        expect:
        applyTemplate('<s2ui:form type="update" beanName="record" idName="key">ok</s2ui:form>', [record: record])
                .contains('name="key" value="99"')

        where:
        type                             | record
        'a bean with dynamic attributes' | dynamicRecord(99)
        'a bean defining getAt(String)'  | new IndexedRecord(values: [key: 99])
        'a bean with a property'         | new KeyedRecord(key: 99)
        'a map'                          | [key: 99, version: 1]
    }

    void 'the attributes a subclass consumes with a required one are not rendered by #tag'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockTagLib(FormatTagLib).grailsTagDateHelper = new DefaultGrailsTagDateHelper()
        mockSubclass(ConsumingSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'user.username') >> null
        }

        when:
        String output = applyTemplate("<consume:form type=\"save\" beanName=\"user\"><consume:$tag name=\"username\" " +
                'prefix="user." labelCodeDefault="Name" data-extra="1"/></consume:form>', [user: command])

        then:
        output.contains('name="user.username"')
        output.contains('data-extra="1"')
        output.contains('>Name</label>')
        !output.contains('prefix=')
        !output.contains('labelCodeDefault')

        where:
        tag << ['textFieldRow', 'passwordFieldRow', 'checkboxRow', 'dateFieldRow']
    }

    void 'a subclass which consumes attributes leaves the map of the caller alone'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockSubclass(ConsumingSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'user.username') >> command.username
        }
        def attributes = [name: 'username', prefix: 'user.', labelCodeDefault: 'Name']

        when:
        String output = applyTemplate('<consume:form type="save" beanName="user">' +
                '${raw(consume.textFieldRow(attributes))}${raw(consume.textFieldRow(attributes))}</consume:form>',
                [user: command, attributes: attributes])

        then:
        output.count('name="user.username" value="anna"') == 2
        attributes == [name: 'username', prefix: 'user.', labelCodeDefault: 'Name']
    }

    void 'a subclass adds feedback to the valid field of #tag'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockTagLib(FormatTagLib).grailsTagDateHelper = new DefaultGrailsTagDateHelper()
        mockSubclass(WarningSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'username') >> null
        }

        when:
        String output = applyTemplate("<warn:form type=\"save\" beanName=\"user\"><warn:$tag name=\"username\" " +
                'from="${[]}"/></warn:form>', [user: command])

        then:
        output.count('Warning for username') == 1
        !output.contains('is-invalid')

        where:
        tag << ['textFieldRow', 'passwordFieldRow', 'checkboxRow', 'dateFieldRow', 'selectRow']
    }

    void 'a subclass replaces the feedback of an invalid field'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        command.errors.rejectValue('username', 'invalid', 'Bad name')
        mockSubclass(WarningSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'username') >> command.username
        }

        when:
        String output = applyTemplate('<warn:form type="save" beanName="user"><warn:textFieldRow name="username"/></warn:form>',
                [user: command])

        then:
        output.contains('class="form-control is-invalid"')
        output.count('Warning for username') == 1
        !output.contains('Bad name')
    }

    void 'the name a subclass leaves in the attributes is rendered by #tag'() {
        given:
        def command = new ForgotPasswordCommand(username: 'anna')
        mockTagLib(FormatTagLib).grailsTagDateHelper = new DefaultGrailsTagDateHelper()
        mockSubclass(RetainingSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(command, 'user.username') >> null
        }

        when:
        String output = applyTemplate("<retain:form type=\"save\" beanName=\"user\"><retain:$tag name=\"username\"/></retain:form>",
                [user: command])

        then: 'the returned name is used for the label only'
        output.contains(' name="username"')
        output.contains(' for="user.username"')
        !output.contains(' name="user.username"')

        where:
        tag << ['textFieldRow', 'passwordFieldRow', 'checkboxRow', 'dateFieldRow']
    }

    void 'validation fields use the text field row a subclass overrides in its own namespace'() {
        given:
        mockSubclass(RowSecurityUiTagLib).uiPropertiesStrategy = Stub(PropertiesStrategy) {
            getProperty(_ as StubProfile, 'question1') >> 'First pet?'
        }
        grailsApplication.addToLoaded(StubProfile)

        when:
        String output = applyTemplate('<row:form type="save" beanName="user"><row:cmdValidationFields myfields="${fields}" ' +
                'validations="${validations}" user="anna" validationUserLookUpProperty="user" domainClassName="${domain}"/></row:form>',
                [user: new StubBean(), fields: [ANSWER_1, ANSWER_2], validations: [REX], domain: StubProfile.name])

        then:
        output.contains('[answer1|First pet?|Rex|Wrong][answer2|')
        !output.contains('<input')
    }

    private static DynamicRecord dynamicRecord(Object key) {
        def record = new DynamicRecord()
        record['key'] = key
        record
    }

    /** Registers the library under test first, as mocking it again would fail once a subclass has added its namespace. */
    private <T> T mockSubclass(Class<T> type) {
        assert tagLib
        mockTagLib(type)
    }
}

class DynamicRecord implements DynamicAttributes {
    int version = 1
}

class IndexedRecord {
    int version = 1
    Map<String, Object> values = [:]

    Object getAt(String name) { values[name] }
}

class KeyedRecord {
    int version = 1
    Object key
}

class StubBean {
    Long id
    Object errors
}

class StubErrors {
    List<String> fields = []

    boolean hasErrors() { fields }

    boolean hasFieldErrors(String field) { field in fields }

    List getFieldErrors(String field) { [] }
}

class StubProfile {
    static StubProfile findWhere(Map query) {
        query == [user: 'anna'] ? new StubProfile() : null
    }
}

class TabInfo {
    String name
    String message
}

class FieldInfo {
    String prop
    String labelDomain
    String labelMessage
    String domain
}

class ValidationInfo {
    String valueTxt
    String errorMsg
}

/** Calls the inherited methods from tags of its own, as a tag library of an application does. */
@TagLib
class ExtendedSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'ext'

    def panel = { attrs ->
        attrs = [:] + attrs
        out << getRequiredAttribute(attrs, 'title', 'panel') << '|' << extractFormUseToken(attrs) << '|'
        out << extractFormType(attrs) << '|' << extractFormBean(attrs) << '|' << extractFormCssClass(attrs) << '|'
        writeRemainingAttributes(out, attrs)
    }

    def buffered = { attrs ->
        def writer = new StringWriter()
        writeDocumentReady(writer, 'init();')
        writeRemainingAttributes(writer, attrs)
        out << '[' << writer.toString() << ']'
    }
}

/** Overrides the inherited methods with their untyped parameters. */
@TagLib
class OverridingSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'custom'

    @Override
    protected getRequiredAttribute(attrs, String name, String tagName) {
        'custom.' + super.getRequiredAttribute(attrs, name, tagName)
    }

    @Override
    protected String extractFormType(Map attrs) {
        'custom' + super.extractFormType(attrs).capitalize()
    }

    @Override
    protected String extractFormCssClass(Map attrs) {
        ' class="custom ' + attrs.remove('class') + '"'
    }

    @Override
    protected void writeDocumentReady(writer, javascript) {
        writer << '<script>' << javascript << '</script>'
    }

    @Override
    protected void writeRemainingAttributes(writer, attrs) {
        writer << (attrs.keySet() - 'controller')
    }
}

/** Consumes an attribute of its own together with a required one. */
@TagLib
class ConsumingSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'consume'

    @Override
    protected getRequiredAttribute(attrs, String name, String tagName) {
        // the tags have consumed the optional attributes they read before the required one
        assert tagName == 'checkboxRow' || !attrs.containsKey('labelCodeDefault')
        def prefix = attrs.remove('prefix') ?: ''
        prefix + super.getRequiredAttribute(attrs, name, tagName)
    }
}

/** Has feedback for every field, valid or not. */
@TagLib
class WarningSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'warn'

    @Override
    protected String fieldErrors(bean, field) {
        "Warning for $field"
    }
}

/** Derives another name from the required one, which it leaves in the attributes. */
@TagLib
class RetainingSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'retain'

    @Override
    protected getRequiredAttribute(attrs, String name, String tagName) {
        name == 'name' ? 'user.' + attrs[name] : super.getRequiredAttribute(attrs, name, tagName)
    }
}

/** Replaces a tag which another inherited tag calls. */
@TagLib
class RowSecurityUiTagLib extends SecurityUiTagLib {

    static namespace = 'row'

    def textFieldRow = { Map attrs ->
        out << "[$attrs.name|$attrs.labelCodeDefault|$attrs.value|$attrs.errorMsg]"
    }
}

@GrailsCompileStatic
@TagLib
class TestAssetTagLib implements TagLibrary {

    static namespace = 'asset'

    def script(Map attrs, Closure body) {
        out << body()
    }

    def javascript(Map attrs) {
        out << attrs.src
    }

    def deferredScripts(Map attrs) {
        out << 'ready'
    }

    def stylesheet(Map attrs) {
        out << attrs.src
    }
}
