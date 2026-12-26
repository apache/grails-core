/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.grails.forge.buildlogic.shadowjar

import com.github.jengelman.gradle.plugins.shadow.transformers.TransformerContext
import org.apache.tools.zip.ZipOutputStream
import org.gradle.api.GradleException
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

class GrailsShadowLicenseTransformSpec extends Specification {

    private static final String LICENSES_DIRECTORY_FILE = 'META-INF/licenses/vendor.txt'

    def 'keeps the text of a license file that another license holds only #difference'() {
        when: 'a bundled jar has a LICENSE and a license file whose text that LICENSE holds only #difference'
        final entries = shade(
                'META-INF/LICENSE': "Third-party notices\n$held\n",
                'META-INF/licenses/MIT.txt': 'example terms\n',
                (LICENSES_DIRECTORY_FILE): "$text\n"
        )

        then: 'the combined LICENSE holds both texts'
        final lines = entries['META-INF/LICENSE'].readLines()
        lines.contains(held)
        lines.contains(text)

        and: 'the license files are kept at their path, unchanged'
        entries['META-INF/licenses/MIT.txt'] == 'example terms\n'
        entries[LICENSES_DIRECTORY_FILE] == "$text\n"

        where:
        difference                         | held                   | text
        'in another case'                  | 'See licenses/MIT.txt' | 'See licenses/mit.txt'
        'as the start of a longer word'    | 'See licenses/MIT-0'   | 'See licenses/MIT'
    }

    def 'leaves out the text of a license file that another license holds whole'() {
        when: 'a bundled jar has a LICENSE that holds the text of its license file, broken over two lines'
        final entries = shade(
                'META-INF/LICENSE': 'Bundled components\nexample\nterms of MIT\n',
                'META-INF/licenses/MIT.txt': 'example terms of MIT\n'
        )

        then: 'the combined LICENSE holds the text once'
        entries['META-INF/LICENSE'].count('example') == 1

        and: 'the license file is kept at its path'
        entries['META-INF/licenses/MIT.txt'] == 'example terms of MIT\n'
    }

    def 'keeps one copy of the identical license files that two bundled jars carry at one path'() {
        given: 'two bundled jars with the same license file'
        final transform = newTransform()
        transform.transform(context(LICENSES_DIRECTORY_FILE, 'vendor terms\n'))
        transform.transform(context(LICENSES_DIRECTORY_FILE, 'vendor terms\n'))

        when: 'the jar is written'
        final entries = write(transform)

        then: 'the file is written once, and its text is in the combined LICENSE once'
        entries*.key.count(LICENSES_DIRECTORY_FILE) == 1
        entries.find { it.key == 'META-INF/LICENSE' }.value.count('vendor terms') == 1
    }

    def 'fails when two bundled jars carry different license files at one path'() {
        given: 'a bundled jar with a license file'
        final transform = newTransform()
        transform.transform(context(LICENSES_DIRECTORY_FILE, 'vendor terms\n'))

        when: 'another bundled jar has a different file at the same path'
        transform.transform(context(LICENSES_DIRECTORY_FILE, 'other vendor terms\n'))

        then: 'the build fails, as the jar can keep only one of them'
        final e = thrown(GradleException)
        e.message == "Two bundled jars carry different license files at $LICENSES_DIRECTORY_FILE, and the jar can keep only one of them."
    }

    private static GrailsShadowLicenseTransform newTransform() {
        new GrailsShadowLicenseTransform(licenseText: 'Grails license terms')
    }

    private static TransformerContext context(String path, String text) {
        new TransformerContext(path, new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)))
    }

    private static Map<String, String> shade(Map<String, String> files) {
        final transform = newTransform()
        files.each { String path, String text ->
            transform.transform(context(path, text))
        }
        write(transform).collectEntries()
    }

    /**
     * The entries that the transform writes to the jar, by name and text, in the order it writes them.
     */
    private static List<Map.Entry<String, String>> write(GrailsShadowLicenseTransform transform) {
        final bytes = new ByteArrayOutputStream()
        final jar = new ZipOutputStream(bytes)
        transform.modifyOutputStream(jar, false)
        jar.close()
        final entries = []
        new ZipInputStream(new ByteArrayInputStream(bytes.toByteArray())).withCloseable { ZipInputStream written ->
            var entry = written.nextEntry
            while (entry != null) {
                entries << new AbstractMap.SimpleEntry<String, String>(entry.name, new String(written.readAllBytes(), StandardCharsets.UTF_8))
                entry = written.nextEntry
            }
        }
        entries
    }
}
