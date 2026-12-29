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
package org.grails.encoder

import org.springframework.context.support.GenericApplicationContext
import spock.lang.Specification

import grails.core.DefaultGrailsApplication
import org.grails.encoder.impl.BasicCodecLookup
import org.grails.encoder.impl.StandaloneCodecLookup

class CodecLookupHelperSpec extends Specification {

    PrintStream originalErr = System.err
    ByteArrayOutputStream err = new ByteArrayOutputStream()
    GenericApplicationContext context = new GenericApplicationContext()

    void setup() {
        System.setErr(new PrintStream(err, true, 'UTF-8'))
    }

    void cleanup() {
        System.setErr(originalErr)
        context.close()
    }

    void 'a codec the lookup has no codec for is reported once, and nothing encodes with it'() {
        given: 'a lookup with no codecs, as an application without the codecs plugin had'
            DefaultGrailsApplication grailsApplication = applicationWith(new BasicCodecLookup())
            String codecName = "unregistered${System.nanoTime()}"

        when:
            Encoder first = CodecLookupHelper.lookupEncoder(grailsApplication, codecName)
            Encoder second = CodecLookupHelper.lookupEncoder(grailsApplication, codecName)

        then:
            first == null
            second == null
            err.toString('UTF-8').count("No codec named '${codecName}' is registered") == 1
    }

    void 'a registered codec, and the codec named none, are found without a warning'() {
        given:
            StandaloneCodecLookup codecLookup = new StandaloneCodecLookup(registerMetaMethods: false)
            codecLookup.afterPropertiesSet()
            DefaultGrailsApplication grailsApplication = applicationWith(codecLookup)

        expect:
            CodecLookupHelper.lookupEncoder(grailsApplication, 'HTML').encode('<b>') == '&lt;b&gt;'
            CodecLookupHelper.lookupEncoder(grailsApplication, 'none') != null
            !err.toString('UTF-8').contains('No codec named')
    }

    void 'a codec name is logged without the characters that could start a forged line'() {
        given:
            DefaultGrailsApplication grailsApplication = applicationWith(new BasicCodecLookup())
            String unique = "unregistered${System.nanoTime()}"

        when:
            CodecLookupHelper.lookupEncoder(grailsApplication, "${unique}\nWARN forged\r\u2028line\u0000")
            CodecLookupHelper.lookupEncoder(grailsApplication, "long${unique}" + 'x' * 200)

        then:
            String log = err.toString('UTF-8')
            log.contains("No codec named '${unique}?WARN forged??line?' is registered")
            !log.contains('\nWARN forged')
            log.contains("No codec named 'long${unique}" + 'x' * (100 - "long${unique}".length()) + "...' is registered")
    }

    // Last: it fills the names this JVM reports, so a later feature would see no warning.
    void 'no more codec names are reported once a hundred have been'() {
        given: 'an application that names a codec from request values'
            DefaultGrailsApplication grailsApplication = applicationWith(new BasicCodecLookup())
            String prefix = "unregistered${System.nanoTime()}-"

        when:
            101.times { int i -> CodecLookupHelper.lookupEncoder(grailsApplication, "${prefix}${i}") }

        then: 'the names remembered stay bounded, and the one past them is not reported'
            String log = err.toString('UTF-8')
            log.count("No codec named '${prefix}") <= 100
            !log.contains("No codec named '${prefix}100'")
    }

    private DefaultGrailsApplication applicationWith(CodecLookup codecLookup) {
        context.beanFactory.registerSingleton('codecLookup', codecLookup)
        context.refresh()
        DefaultGrailsApplication grailsApplication = new DefaultGrailsApplication()
        grailsApplication.mainContext = context
        grailsApplication
    }
}
