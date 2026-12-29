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
package org.apache.grails.gradle.model.cli

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.atomic.AtomicInteger

import spock.lang.IgnoreIf
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * The file a tool gives its result in, beside the file of arguments it was started with: where it is,
 * what is written to it, and what is refused.
 */
class ToolResultFileSpec extends Specification {

    private static final String NOT_MADE_OF_JSON = 'is not made of maps, lists, texts, numbers, booleans and null'
    private static final String NOT_A_JSON_NUMBER = 'has a number that JSON does not have: NaN or an infinity'

    @TempDir
    File dir

    @Unroll
    def "the result of a tool started with the arguments #name is given in #result, beside them"() {
        given:
        File run = new File(dir, '.grails/run')

        expect:
        ToolResultFile.of(new File(run, name)) == (result == null ? null : new File(run, result))

        where:
        name                            || result
        'command-args-1.json'           || 'tool-result-1.json'
        'command-args-42.json'          || 'tool-result-42.json'
        'command-args-007.json'         || 'tool-result-007.json'
        'command-args-123456789.json'   || 'tool-result-123456789.json'
        'command-args-1234567890.json'  || null
        'command-args-.json'            || null
        'command-args-a.json'           || null
        'command-args-1.json.bak'       || null
        'command-args-1.yml'            || null
        'arguments.json'                || null
        'tool-result-1.json'            || null
    }

    def "the result of arguments given by a relative path is beside them all the same, and a tool started without a file of arguments gives its result to nobody"() {
        expect:
        ToolResultFile.of(new File('command-args-7.json')) == new File('tool-result-7.json').absoluteFile
        ToolResultFile.of(null) == null
    }

    @Unroll
    def "a result that is #title is written as the JSON #json"() {
        expect:
        ToolResultFile.toJson(result) == json

        where:
        title                          | result                                                       || json
        'nothing'                      | null                                                         || 'null'
        'a boolean'                    | true                                                         || 'true'
        'a text, in ASCII'             | 'é "q" \\ \n'                                                || '"\\u00e9 \\"q\\" \\\\ \\n"'
        'a text that is made up'       | "x${1 + 1}"                                                  || '"x2"'
        'any other sequence of text'   | new StringBuilder('built')                                   || '"built"'
        'an integer'                   | 7                                                            || '7'
        'a long'                       | -7L                                                          || '-7'
        'a short'                      | (short) 300                                                  || '300'
        'a byte'                       | (byte) -8                                                    || '-8'
        'a big integer'                | 12345678901234567890123G                                     || '12345678901234567890123'
        'a decimal, as it is written'  | 1.50G                                                        || '1.50'
        'a decimal with an exponent'   | new BigDecimal('1E+3')                                       || '1E+3'
        'a double'                     | 1.5d                                                         || '1.5'
        'a large double'               | 1e20d                                                        || '1.0E20'
        'a float, as a float is shown' | 0.1f                                                         || '0.1'
        'an empty list and map'        | [[], [:]]                                                    || '[[],{}]'
        'a map, in its order'          | [z: [1, 'b', null], a: [ok: false]]                          || '{"z":[1,"b",null],"a":{"ok":false}}'
        'a map with keys made up'      | [("k${1}".toString()): 1, (new StringBuilder('j')): 2]       || '{"k1":1,"j":2}'
    }

    @Unroll
    def "a result that #title is refused, and the reason finishes the sentence: The result ..."() {
        when:
        ToolResultFile.toJson(result)

        then:
        ToolResultFile.Refused refused = thrown()
        refused.message == reason

        where:
        title                                        | result                                            || reason
        'is not a number'                            | Double.NaN                                        || NOT_A_JSON_NUMBER
        'is an infinity'                             | Double.POSITIVE_INFINITY                          || NOT_A_JSON_NUMBER
        'is an infinity of a float'                  | Float.NEGATIVE_INFINITY                           || NOT_A_JSON_NUMBER
        'has an infinity inside it'                  | [values: [1, Double.NEGATIVE_INFINITY]]           || NOT_A_JSON_NUMBER
        'is a number of another kind'                | new AtomicInteger(1)                              || NOT_MADE_OF_JSON
        'is an object'                               | new Object()                                      || NOT_MADE_OF_JSON
        'has a date in it'                           | [when: new Date(0)]                               || NOT_MADE_OF_JSON
        'is a set, which has no order'               | ['a', 'b'] as Set                                 || NOT_MADE_OF_JSON
        'is a character'                             | 'a' as char                                       || NOT_MADE_OF_JSON
        'has a number for a key'                     | [(1): 'one']                                      || 'has a map with a key that is not text'
        'has no key'                                 | [(null): 'none']                                  || 'has a map with a key that is not text'
        'has two keys of the same text'              | sameTextTwice()                                   || 'has a map with two keys of the same text'
        'is nested more than 32 deep'                | nested(33)                                        || 'is nested more than 32 deep'
        'has a map nested more than 32 deep'         | [result: nested(32)]                              || 'is nested more than 32 deep'
        'has more bytes than the file can have'      | 'x' * (ToolResultFile.MAX_BYTES - 1)              || 'has more than 262144 bytes as JSON'
    }

    def "a result as deep and as large as the file can have is written"() {
        expect:
        ToolResultFile.toJson(nested(ToolResultFile.MAX_DEPTH)) == '[' * 32 + '"x"' + ']' * 32
        ToolResultFile.toJson('x' * (ToolResultFile.MAX_BYTES - 2)).length() == ToolResultFile.MAX_BYTES
    }

    def "a result is written to a new file as its JSON, in ASCII"() {
        given:
        File file = new File(dir, 'tool-result-1.json')

        when:
        ToolResultFile.write(file, [report: 'é', rows: 2])

        then:
        file.getText('US-ASCII') == '{"report":"\\u00e9","rows":2}'
    }

    def "a result that is refused writes no file"() {
        given:
        File file = new File(dir, 'tool-result-1.json')

        when:
        ToolResultFile.write(file, [rows: Double.NaN])

        then:
        ToolResultFile.Refused refused = thrown()
        refused.message == NOT_A_JSON_NUMBER
        !file.exists()
    }

    def "a file of that name that is there is not written over"() {
        given:
        File file = new File(dir, 'tool-result-1.json')
        file.text = 'left by another tool'

        when:
        ToolResultFile.write(file, [rows: 2])

        then:
        thrown(FileAlreadyExistsException)
        file.text == 'left by another tool'
    }

    @IgnoreIf({ os.windows })
    def "the file of a result is one only the user can read and write"() {
        given:
        File file = new File(dir, 'tool-result-1.json')

        when:
        ToolResultFile.write(file, 'done')

        then:
        Files.getPosixFilePermissions(file.toPath()) == [PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE] as Set
        file.text == '"done"'
    }

    @IgnoreIf({ os.windows })
    def "a link of the name of the file is not followed when a result is written"() {
        given:
        File target = new File(dir, 'elsewhere.txt')
        target.text = 'not to be written'
        File link = new File(dir, 'tool-result-1.json')
        Files.createSymbolicLink(link.toPath(), target.toPath())

        when:
        ToolResultFile.write(link, [rows: 2])

        then:
        thrown(FileAlreadyExistsException)
        target.text == 'not to be written'
    }

    def "the file of a result is removed, and removing one that is not there is done as well"() {
        given:
        File file = new File(dir, 'tool-result-1.json')
        file.text = '{}'

        expect:
        ToolResultFile.remove(file)
        !file.exists()
        ToolResultFile.remove(file)
    }

    def "what cannot be removed under the name of the file is said"() {
        given: 'a directory with something in it'
        File directory = new File(dir, 'tool-result-1.json')
        directory.mkdirs()
        new File(directory, 'inside.txt').text = 'kept'

        expect:
        !ToolResultFile.remove(directory)
        new File(directory, 'inside.txt').text == 'kept'
    }

    @IgnoreIf({ os.windows })
    def "a link of the name of the file is removed itself, and what it leads to is kept"() {
        given:
        File target = new File(dir, 'elsewhere.txt')
        target.text = 'kept'
        File link = new File(dir, 'tool-result-1.json')
        Files.createSymbolicLink(link.toPath(), target.toPath())

        expect:
        ToolResultFile.remove(link)
        !Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS)
        target.text == 'kept'
    }

    // lists inside one another, as many as the depth, around a text
    private static Object nested(int depth) {
        Object value = 'x'
        depth.times { value = [value] }
        value
    }

    // a map with the key a as a string and as another sequence of text
    private static Map sameTextTwice() {
        Map map = new LinkedHashMap()
        map.put('a', 1)
        map.put(new StringBuilder('a'), 2)
        map
    }
}
