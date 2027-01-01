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
package grails.gsp.boot

import org.springframework.context.support.GenericApplicationContext
import org.springframework.core.env.MapPropertySource

import grails.core.GrailsApplication
import grails.plugins.metadata.GrailsPluginDescriptor
import org.grails.commons.CodecArtefactHandler
import org.grails.encoder.CodecLookup
import org.grails.plugins.codecs.CodecsGrailsPlugin
import org.grails.plugins.codecs.DefaultCodecLookup

import spock.lang.Specification

/**
 * A Spring Boot application has no plugin to register codec artefacts, so the codec lookup of the
 * codecs module finds its codecs through what this application reports: the codecs a Grails
 * application has, once the application chooses a codec for expressions.
 */
class StandaloneGrailsApplicationCodecsSpec extends Specification {

    private final GenericApplicationContext context = new GenericApplicationContext()

    void cleanup() {
        context.close()
    }

    void 'an application that sets #settings has the codecs a Grails application has'() {
        when:
        CodecLookup codecLookup = codecLookup(settings)

        then: 'each codec is found by name, and the HTML codec follows the configuration'
        codecLookup.lookupEncoder('HTML').encode('<a href="x">é</a>') == expectedHtml
        codecLookup.lookupEncoder('HTML4').encode('é') == '&eacute;'
        codecLookup.lookupEncoder('JavaScript').encode("'") == '\\u0027'
        codecLookup.lookupEncoder('URL').encode('a b') == 'a+b'
        codecLookup.lookupEncoder('Raw').encode('<b>') == '<b>'
        codecLookup.lookupDecoder('HTML').decode('&lt;b&gt;') == '<b>'

        where:
        settings                                                                                 | expectedHtml
        ['grails.views.gsp.codecs.expression': 'html']                                           | '&lt;a href=&quot;x&quot;&gt;é&lt;/a&gt;'
        ['grails.views.gsp.codecs.expression': 'raw']                                            | '&lt;a href=&quot;x&quot;&gt;é&lt;/a&gt;'
        ['grails.views.default.codec': 'html']                                                   | '&lt;a href=&quot;x&quot;&gt;é&lt;/a&gt;'
        ['grails.views.gsp.codecs.expression': 'html', 'grails.views.gsp.htmlcodec': 'html4']    | '&lt;a href=&quot;x&quot;&gt;&eacute;&lt;/a&gt;'
    }

    void 'an application that #settings has no codecs, so GSP writes expressions as they are'() {
        when:
        CodecLookup codecLookup = codecLookup(configuration)

        then: 'the HTML codec GSP names for expressions by default, which a compiled page keeps, is not found'
        codecLookup.lookupEncoder('html') == null
        codecLookup.lookupEncoder('JavaScript') == null
        codecLookup.lookupEncoder('none') != null

        where:
        settings                                                  | configuration
        'sets no codec'                                           | [:]
        'sets the expression codec to none'                       | ['grails.views.gsp.codecs.expression': 'none']
        'sets the expression codec to NONE'                       | ['grails.views.gsp.codecs.expression': 'NONE']
        'leaves the expression codec empty'                       | ['grails.views.gsp.codecs.expression': '']
        'leaves the expression codec blank'                       | ['grails.views.gsp.codecs.expression': ' ']
        'leaves the expression codec empty over a default codec'  | ['grails.views.gsp.codecs.expression': '', 'grails.views.default.codec': 'html']
        'sets the default codec to none'                          | ['grails.views.default.codec': 'none']
        'sets only the scriptlet codec'                           | ['grails.views.gsp.codecs.scriptlet': 'html']
        'leaves only the static parts codec empty'                | ['grails.views.gsp.codecs.staticparts': '']
        'sets only the taglib codecs'                             | ['grails.views.gsp.codecs.taglib': 'html', 'grails.views.gsp.codecs.taglibdefault': 'html']
        'sets only the HTML codec variant'                        | ['grails.views.gsp.htmlcodec': 'xml']
    }

    void 'the codec artefacts are the ones the codecs plugin provides a Grails application'() {
        given:
        StandaloneGrailsApplication grailsApplication = application(['grails.views.gsp.codecs.expression': 'html'])

        expect:
        grailsApplication.getArtefacts(CodecArtefactHandler.TYPE)*.clazz ==
                (CodecsGrailsPlugin.getAnnotation(GrailsPluginDescriptor).providedArtefacts() as List)
        grailsApplication.getArtefacts('Controller').length == 0
    }

    private CodecLookup codecLookup(Map<String, Object> settings) {
        DefaultCodecLookup codecLookup = new DefaultCodecLookup(application(settings))
        codecLookup.afterPropertiesSet()
        codecLookup
    }

    private StandaloneGrailsApplication application(Map<String, Object> settings) {
        context.environment.propertySources.addFirst(new MapPropertySource('test', settings))
        StandaloneGrailsApplication grailsApplication = new StandaloneGrailsApplication()
        grailsApplication.applicationContext = context
        // as the auto-configuration does, so a codec reads the configuration
        context.beanFactory.registerSingleton('grailsApplication', grailsApplication)
        context.beanFactory.addBeanPostProcessor(
                new StandaloneGrailsApplicationAwareBeanPostProcessor(context.beanFactory.getBeanProvider(GrailsApplication)))
        context.refresh()
        grailsApplication
    }
}
