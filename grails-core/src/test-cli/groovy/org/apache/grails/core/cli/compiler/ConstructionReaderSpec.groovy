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
package org.apache.grails.core.cli.compiler

import org.codehaus.groovy.control.Phases
import org.codehaus.groovy.control.messages.WarningMessage

import org.apache.grails.core.cli.ApplicationTool
import org.apache.grails.core.cli.GrailsTool
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Unroll

/**
 * What a property of a tool is once an instance of the tool is made, as the compiler reads it from the code
 * that runs then: the field initializers, the initializer blocks and the constructors, with the methods they
 * call. A value is recorded only when that code leaves it a constant on every way it can go, and nothing that
 * is not read and can reach the tool runs after it; otherwise the name is not recorded, and a
 * {@code startsApplication} or {@code readsInput} that cannot be read is an error.
 */
class ConstructionReaderSpec extends Specification {

    private static final String APPLICATION = 'org.apache.grails.core.cli.ApplicationTool'
    private static final String HANDLE = 'boolean handle(org.apache.grails.core.cli.ExecutionContext executionContext) { true }'

    // code that is not read and is not given the command, which can reach it only when it was handed out before
    private static final String AFTER = "System.getProperty('greet.after')"

    private static final String STARTS_NOT_READ = 'startsApplication of TailCommand has to be the constant true or false, ' +
            'where it is declared or in every constructor: the build reads it without running the tool.'

    @TempDir
    File dir

    private int compilations

    @Unroll
    def "code a constructor runs after it sets the name, which is not given the command, leaves the name known: #how"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    String other = 'x'
    int count
    boolean flag
    List<String> words = ['a']
    static int created
    static final int LIMIT = 3
    ${members}
    GreetCommand() {
        name = 'other'
        ${statement}
        ${AFTER}
    }
    ${HANDLE}
    static class Nested { class Part { } }
}
""")

        then: 'the name recorded is the name the command has when it is made'
        compiled.errors.isEmpty()
        recordedName(compiled) == 'other'
        madeName(compiled) == 'other'

        where:
        how                                                                    | members                                                                     | statement
        'a string is made of constants'                                        | ''                                                                          | 'String text = "made ${1}"'
        'an array is made of a size'                                           | ''                                                                          | 'String[] two = new String[2]'
        'a map of constants is made'                                           | ''                                                                          | 'Map<String, Integer> counts = [a: 1]'
        'a map is made with a key that is worked out'                          | ''                                                                          | 'Map<String, Integer> counts = [(other): 1]'
        'a range of constants is made'                                         | ''                                                                          | 'List<Integer> range = 1..2'
        'a range of a variable is made'                                        | ''                                                                          | 'int last = 2; List<Integer> range = 1..last'
        'a number is negated'                                                  | ''                                                                          | 'int one = 1; int minus = -one'
        'a number is given its sign'                                           | ''                                                                          | 'int one = 1; int plus = +one'
        'the bits of a number are flipped'                                     | ''                                                                          | 'int one = 1; int flipped = ~one'
        'a variable is assigned'                                               | ''                                                                          | "String text\ntext = 'y'"
        'a variable is counted up after it is read'                            | ''                                                                          | 'int i = 0; i++'
        'a variable is counted up before it is read'                           | ''                                                                          | 'int i = 0; ++i'
        'whether the command is of a type is asked'                            | ''                                                                          | 'boolean runs = this instanceof Runnable'
        'whether the command is not of a type is asked'                        | ''                                                                          | 'boolean runs = this !instanceof Runnable'
        'a static field is read'                                               | ''                                                                          | 'int limit = LIMIT'
        'a static field is assigned'                                           | ''                                                                          | 'created = 1'
        'a field is read without its getter'                                   | ''                                                                          | 'String text = this.@other'
        'another property is read through this'                                | ''                                                                          | 'String text = this.other'
        'a getter written by hand that returns a constant is read'             | "String getLabel() { 'label' }"                                             | 'String text = label'
        'another field is assigned without its setter'                         | ''                                                                          | "this.@other = 'y'"
        'an element of a list is added to'                                     | ''                                                                          | "words[0] += 'b'"
        'a property of another object is added to'                             | ''                                                                          | "Map<String, String> labels = [text: 'a']; labels.text += 'b'"
        'an elvis gives a property or a constant'                              | ''                                                                          | "String text = other ?: 'fallback'"
        'the getter the compiler writes for another property is called'        | ''                                                                          | 'String text = getOther()'
        'the getter the compiler writes for a boolean property is called'      | ''                                                                          | 'boolean set = isFlag()'
        'a static nested class is made'                                        | ''                                                                          | 'Object nested = new Nested()'
        'an inner class of another class is made'                              | ''                                                                          | 'Nested nested = new Nested(); Object part = new Nested.Part(nested)'
        'a method of each element of a list is called'                         | ''                                                                          | 'List<Integer> sizes = words*.size()'
        'a property of each element of a list is read'                         | ''                                                                          | 'List<Boolean> empties = words*.empty'
        'a getter written by hand is read through this'                        | "String getLabel() { 'label' }"                                             | 'String text = this.label'
        'a method is called beside one of its name that takes other arguments' | 'private void prepare() { count = 1 }\nprivate void prepare(String mode, String level) { name = mode }' | 'prepare()'
        'a method of its class that returns a number is called'                | 'private Integer counted() { 1 }'                                           | 'Integer n = counted()'
        'a static method named as the setter of the name is declared'          | 'static void setName(String first, String last) { }'                        | ''
        'another property is set through a cast of it to its class'            | ''                                                                          | '((GreetCommand) this).count = 2'
        'another property is set through a cast of it to a type it has'        | ''                                                                          | '((org.apache.grails.core.cli.GrailsTool) this).count = 2'
        'the command is given to a method of its class that does not keep it'  | 'private static void examine(GreetCommand command) { command.count = 1 }'   | 'examine(this)'
        'a method is called without a parameter whose default is a constant'   | "private void prepare(String mode = 'quiet') { count = 1 }"                 | 'prepare()'
        'the context of ApplicationTool is read'                               | ''                                                                          | 'Object context = getApplicationContext()'
        'the context of ApplicationTool is set'                                | ''                                                                          | 'setApplicationContext(null)'
        'startsApplication of ApplicationTool is read'                         | ''                                                                          | 'boolean starts = isStartsApplication()'
        'startsApplication of ApplicationTool is read by its getter'           | ''                                                                          | 'boolean starts = getStartsApplication()'
        'readsInput of GrailsTool is read'                                     | ''                                                                          | 'boolean reads = isReadsInput()'
        'readsInput of GrailsTool is read by its getter'                       | ''                                                                          | 'boolean reads = getReadsInput()'
        'readsInput of GrailsTool is set'                                      | ''                                                                          | 'setReadsInput(false)'
    }

    @Unroll
    def "a constructor that hands the command out leaves the name known until code that is not read runs, which may then set it: #how"() {
        when:
        ToolCompilation kept = compile('GreetCommand', handing(members, statement, ''))
        ToolCompilation handedOn = compile('GreetCommand', handing(members, statement, AFTER))

        then: 'without code that is not read after it, the name is the one set'
        recordedName(kept) == 'other'
        madeName(kept) == 'other'

        and: 'with it, the command gets no descriptor and keeps its registration'
        handedOn.errors.isEmpty()
        recordedName(handedOn) == null
        registered(handedOn) == ['example.GreetCommand']

        where:
        how                                                               | members                                          | statement
        'a string that holds it is made'                                  | ''                                               | 'String text = "made by ${this}"'
        'an array that holds it is made'                                  | ''                                               | 'Object[] all = new Object[] { this }'
        'a map that holds it is made'                                     | ''                                               | 'Map<String, Object> all = [command: this, count: 1]'
        'a getter written by hand that can return it is read'             | 'Object getSelf() { this }'                      | 'Object kept = self'
        'a pointer to a method of it is taken'                            | ''                                               | 'Closure pointer = this.&getOther'
        'an elvis can give it'                                            | ''                                               | 'Object chosen = other ?: this'
        'a ternary can give it on its first way'                          | ''                                               | 'Object chosen = other ? this : null'
        'a ternary can give it on its second way'                         | ''                                               | 'Object chosen = other ? null : this'
        'it is put into a static field'                                   | 'static Object last'                             | 'last = this'
        'it is given to a method of its class that takes any number of arguments' | 'private static void keep(Object... kept) { }' | 'keep(this)'
        'it is given, with more, to a method of its class that takes any number of arguments' | 'private static void keep(Object... kept) { }' | 'keep(this, other)'
        'it is given, in a list, to a method of its class'                | 'private static void keep(List<Object> kept) { }' | 'keep([this])'
        'a method of its class that can return it is called'              | 'private Object self() { this }'                  | 'Object kept = self()'
        'a closure, which holds it, is made'                              | ''                                               | "Closure<String> text = { 'x' }"
        'a field initializer holds it'                                    | 'Object self = this'                             | ''
    }

    @Unroll
    def "a constructor that sets the name in a way that is not read, or gives the command to code that is not read, leaves the name unknown: #how"() {
        when: 'whether it starts the application is said by a method, which what is made does not change'
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION}${traits} {
    String name = 'say-hello'
    String other = 'x'
    int count
    boolean isStartsApplication() { true }
    ${members}
    GreetCommand() {
        name = 'other'
        ${statement}
    }
    ${HANDLE}
}
${others}
""")

        then: 'the command gets no descriptor, and keeps its registration'
        compiled.errors.isEmpty()
        recordedName(compiled) == null
        registered(compiled) == ['example.GreetCommand']

        where:
        how                                                               | traits                                        | members                                                                        | others                                                | statement
        'it is the key of a map, which asks it for its hash'              | ''                                            | ''                                                                             | ''                                                    | 'Map<Object, Integer> counts = [(this): 1]'
        'a range of it is made, which compares it'                        | ''                                            | ''                                                                             | ''                                                    | 'Object range = this..this'
        'it is negated, which is a method of it'                          | ''                                            | ''                                                                             | ''                                                    | 'Object negated = -this'
        'an element of it is read'                                        | ''                                            | ''                                                                             | ''                                                    | "Object value = this['other']"
        'an element of it is added to'                                    | ''                                            | ''                                                                             | ''                                                    | "this['other'] += 'y'"
        'a property is counted up after it is read'                       | ''                                            | ''                                                                             | ''                                                    | 'count++'
        'a property is counted up before it is read'                      | ''                                            | ''                                                                             | ''                                                    | '++count'
        'the name and another variable are assigned at once'              | ''                                            | ''                                                                             | ''                                                    | "String second\n(name, second) = ['another', 'y']"
        'the name is assigned through a reference that may be null'       | ''                                            | ''                                                                             | ''                                                    | "this?.name = 'another'"
        'the name is assigned by a name worked out'                       | ''                                            | ''                                                                             | ''                                                    | "this.\"\${'na' + 'me'}\" = 'another'"
        'a method is called without a parameter whose default is worked out' | ''                                         | "private void prepare(String mode = System.getProperty('greet.mode')) { }"   | ''                                                    | 'prepare()'
        'a default method of an interface it implements is called'        | ', Preparing'                                 | ''                                                                             | 'interface Preparing { default void prepare() { } }'  | 'prepare()'
        'getDescription of GrailsTool, which is not read, is called'      | ''                                            | ''                                                                             | ''                                                    | 'String text = getDescription()'
        'an accessor of ToolSupport, which is not read, is called'        | ', org.apache.grails.core.cli.ToolSupport'    | 'boolean handle() { true }'                                                    | ''                                                    | 'Object context = getExecutionContext()'
        'the getter of an annotated property, which a transformation may write, is called' | ''                           | "@Deprecated String label = 'y'"                                               | ''                                                    | 'String text = getLabel()'
        'a method whose name is worked out is called'                     | ''                                            | 'void prepare() { }'                                                           | ''                                                    | "this.\"\${'pre' + 'pare'}\"()"
        'a method that always throws is called when a condition holds'    | ''                                            | "private void fail() { throw new IllegalStateException('failed') }"            | ''                                                    | "if (System.getProperty('greet.fail')) { fail() }"
        'a property of it is read through super'                          | ''                                            | ''                                                                             | ''                                                    | 'String text = super.class.name'
        'a property whose name is worked out is read'                     | ''                                            | ''                                                                             | ''                                                    | "Object value = this.\"\${'oth' + 'er'}\""
        'a property it does not have, which the runtime looks for, is read' | ''                                          | ''                                                                             | ''                                                    | 'Object value = missing'
        'a property it does not have is assigned'                         | ''                                            | ''                                                                             | ''                                                    | "missing = 'y'"
        'the name is added to through this'                               | ''                                            | ''                                                                             | ''                                                    | "this.name += '-loudly'"
        'it is assigned to a property of another object'                  | ''                                            | ''                                                                             | ''                                                    | 'Map<String, Object> holder = [:]; holder.command = this'
        'it cannot be made: its constructor throws'                       | ''                                            | ''                                                                             | ''                                                    | "throw new IllegalStateException('not made')"
        'it cannot be made: an initializer block throws'                  | ''                                            | "{ throw new IllegalStateException('not made') }"                              | ''                                                    | ''
        'an anonymous class is made, whose constructor is given it'       | ''                                            | ''                                                                             | ''                                                    | 'Runnable task = new Runnable() { void run() { } }'
        'an inner class is made, whose constructor is given it'           | ''                                            | 'class Inner { }'                                                              | ''                                                    | 'Object inner = new Inner()'
        'a method of its class named as one the runtime gives every object is called' | ''                                | 'private static void inspect(GreetCommand command) { }'                        | ''                                                    | 'inspect(this)'
        'a list is made with the elements of another spread into it'      | ''                                            | ''                                                                             | ''                                                    | 'List<Object> copy = [*[other]]'
        'it is added to an element of a list, which is a method of the element' | ''                                      | ''                                                                             | ''                                                    | "List<Object> all = ['a']; all[0] += this"
        'something that is not read is made of it'                        | ''                                            | ''                                                                             | ''                                                    | 'List<Object> all = new ArrayList<Object>([this])'
        'an elvis gives it when it is true, which asks it whether it is'  | ''                                            | ''                                                                             | ''                                                    | 'Object chosen = this ?: other'
        'a setter of two arguments is written by hand'                    | ''                                            | 'void setName(String first, String last) { name = first + last }'             | ''                                                    | "setName('say', 'hello')"
        'a memoized method, whose closure holds it, is called'            | ''                                            | '@groovy.transform.Memoized String twice(String text) { text + text }'         | ''                                                    | "String text = twice('a')"
    }

    @Unroll
    def "where the code a constructor runs can go two ways, the name is known when both leave it the same: #how"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    String other = 'x'
    private String rename() { name = 'renamed'; 'r' }
    GreetCommand() {
        ${statement}
    }
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        madeName(compiled) == name

        where:
        how                                                    | statement                                                                                          || recorded  | name
        'an elvis may run what sets it'                        | 'String text = other ?: rename()'                                                                  || null      | 'say-hello'
        'an elvis runs what sets it first'                     | "String text = rename() ?: 'fallback'"                                                             || 'renamed' | 'renamed'
        'the two ways of a ternary set it differently'         | "String text = other ? rename() : 'x'"                                                             || null      | 'renamed'
        'both ways of a ternary set it alike'                  | 'String text = other ? rename() : rename()'                                                        || 'renamed' | 'renamed'
        'the right side of && may set it'                      | 'boolean both = other && rename()'                                                                 || null      | 'renamed'
        'the right side of || may set it'                      | 'boolean either = other || rename()'                                                               || null      | 'say-hello'
        'the other way of a condition throws'                  | "if (other) { name = 'renamed' } else { throw new IllegalStateException('no other') }"           || 'renamed' | 'renamed'
        'both ways set it alike, one hands it out, and code that is not read runs after' | "if (other) { name = 'renamed' } else { name = 'renamed'; Closure<String> text = { 'x' } }\nSystem.getProperty('greet.after')" || null | 'renamed'
        'the first way of a condition throws'                  | "if (!other) { throw new IllegalStateException('no other') }\nname = 'renamed'"                  || 'renamed' | 'renamed'
        'a loop, which is not followed, runs before it is set' | "for (String word : [other]) { println word }\nname = 'renamed'"                                  || 'renamed' | 'renamed'
        'a loop that can return runs before it is set'         | "for (String word : [other]) { if (word) { return } }\nname = 'renamed'"                          || null      | 'say-hello'
        'a loop whose closure returns runs before it is set'   | "for (String word : [other]) { [word].each { return } }\nname = 'renamed'"                        || 'renamed' | 'renamed'
    }

    @Unroll
    def "a method given the command sets the name through its parameter, unless code that is not followed may give the parameter another value: #how"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    List<String> words = ['a', 'b']
    GreetCommand() {
        rename(this, [])
    }
    private static void rename(GreetCommand command, List<GreetCommand> others) {
        ${statement}
        command.name = 'other'
    }
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        madeName(compiled) == 'other'

        where:
        how                                                  | statement                                                       || recorded
        'a loop counts a variable up after reading it'       | "int i = 0\nfor (String word : command.words) { if (word == 'a') { i++ } }" || 'other'
        'a loop counts a variable up before reading it'      | 'int i = 0\nfor (String word : command.words) { ++i }'          || 'other'
        'the parameter is kept in a variable'                | 'Object kept = command'                                         || 'other'
        'a property is read through the parameter'           | 'List<String> copy = command.words'                             || 'other'
        'a loop may give the parameter another command'      | 'for (GreetCommand each : others) { command = each }'           || null
        'one way of a condition gives the parameter another command' | 'if (others) { command = others[0] }'                  || null
        'a closure may give the parameter another command'   | 'Closure<Object> change = { command = others[0] }'              || null
        'the parameter is given another value'               | 'command = others ? others[0] : command'                        || null
    }

    @Unroll
    def "the field of the name is set without its setter only by the class that declares it, and a class that extends it sets the name as it is read: #how"() {
        when:
        ToolCompilation compiled = compile('ImportDataCommand', """
abstract class OldNameCommand implements ${APPLICATION} {
    String name = 'old-name'
    ${base}
}
class ImportDataCommand extends OldNameCommand {
    ${members}
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled, 'example.ImportDataCommand') == recorded
        recorded == null || madeName(compiled, 'example.ImportDataCommand') == recorded

        where:
        how                                                          | base                                               | members                                                          || recorded
        'the class that declares it assigns the field'               | "OldNameCommand() { this.@name = 'import-data' }"  | ''                                                               || 'import-data'
        'the class that extends it assigns the field'                | ''                                                 | "ImportDataCommand() { this.@name = 'import-data' }"            || null
        'the class that extends it calls the setter through super'   | ''                                                 | "ImportDataCommand() { super.setName('import-data') }"          || null
        'the class that extends it calls the constructor it extends' | ''                                                 | "ImportDataCommand() { super(); name = 'import-data' }"         || 'import-data'
        'the class that declares it assigns the field through another reference' | "OldNameCommand() { rename(this) }\nprivate static void rename(OldNameCommand command) { command.@name = 'import-data' }" | '' || null
        'the class that extends it calls a method of the one it extends through super' | "protected void rename() { name = 'import-data' }" | "ImportDataCommand() { super.rename() }\nprotected void rename() { name = 'other-name' }" || 'import-data'
        'the class that extends it reads it through super'           | ''                                                 | "ImportDataCommand() { name = 'import-data'; String text = super.name }" || null
        'the class that extends it has a field of its own of that name with a value' | ''                                 | "private String name = 'import-data'"                           || 'old-name'
        'the class that extends it calls a private method of the one it extends' | "private void rename() { name = 'import-data' }" | 'ImportDataCommand() { rename() }'                           || null
        'the class that extends it sets another property, whose setter sets it' | "String other\nvoid setOther(String value) { name = 'from-setter' }" | "ImportDataCommand() { other = 'y' }" || 'from-setter'
        'the class that extends it sets another property to a variable, whose setter sets it' | "String other\nvoid setOther(String value) { name = 'from-setter' }" | "ImportDataCommand() { String text = 'y'; other = text }" || 'from-setter'
    }

    def "a name set by a class that extends one that has a field of its name is not known"() {
        when:
        ToolCompilation compiled = compile('ImportDataCommand', """
abstract class OldNameCommand implements ${APPLICATION} { String name = 'old-name' }
abstract class RenamedCommand extends OldNameCommand { private String name }
class ImportDataCommand extends RenamedCommand {
    ImportDataCommand() { name = 'import-data' }
    ${HANDLE}
}
""")

        then: 'what the runtime sets by that name is not certain'
        compiled.errors.isEmpty()
        recordedName(compiled, 'example.ImportDataCommand') == null
        registered(compiled) == ['example.ImportDataCommand']
    }

    @Unroll
    def "a final name is what it is declared with unless a constructor sets it, and is then read from the constructor: #how"() {
        when: 'whether it starts the application is said by a method, which what is made does not change'
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION} {
    final String name = 'say-hello'
    String other = 'x'
    boolean isStartsApplication() { true }
    GreetCommand() { ${statement} }
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        recorded == null || madeName(compiled) == recorded

        where:
        how                                          | statement                                  || recorded
        'it sets something else'                     | "other = 'y'"                              || 'say-hello'
        'it compares something'                      | "boolean same = other == 'x'"              || 'say-hello'
        'it assigns the field'                       | "this.@name = 'other'"                     || 'other'
        'it counts the name up after reading it'     | 'name++'                                   || null
        'it counts the name up before reading it'    | '++name'                                   || null
        'it assigns a property by a name worked out' | "this.\"\${'na' + 'me'}\" = 'other'"       || null
    }

    @Unroll
    def "a tool that decides itself how its properties are set or its methods are found does not compile when it declares startsApplication: #method"() {
        when:
        ToolCompilation compiled = compile('TailCommand', """
class TailCommand implements ${APPLICATION} {
    boolean startsApplication = false
    ${method}
    ${HANDLE}
}
""")

        then:
        compiled.errors == [STARTS_NOT_READ]
        !compiled.descriptorFile('example.TailCommand').exists()

        where:
        method << [
                'Object getProperty(String property) { null }',
                'void setProperty(String property, Object value) { }',
                'Object invokeMethod(String method, Object arguments) { null }',
                'Object methodMissing(String method, Object arguments) { null }',
                'Object propertyMissing(String property) { null }',
        ]
    }

    @Unroll
    def "startsApplication of ApplicationTool, which the tool does not declare, is read from what its code does with it: #how"() {
        when:
        ToolCompilation compiled = compile('TailCommand', """
class TailCommand ${declaration} {
    ${members}
    ${HANDLE}
}
${others}
""")

        then:
        compiled.errors == errors
        compiled.descriptor('example.TailCommand')?.startsApplication == starts
        starts == null || madeStartsApplication(compiled, 'example.TailCommand') == starts

        where:
        how                                                                  | declaration                              | others                                                                         | members                                                                                 || errors            | starts
        'a trait of it sets it by a name worked out, in a method that runs later' | "implements Configuring, ${APPLICATION}" | "trait Configuring { void configure() { setProperty('startsApplication', false) } }" | ''                                                                         || []                | true
        'a trait of it sets it in a method that runs later'                  | "implements Configuring, ${APPLICATION}" | 'trait Configuring { void configure() { startsApplication = false } }'         | ''                                                                                      || []                | true
        'a trait of it sets it when it gives its fields their values'        | "implements Quiet, ${APPLICATION}"       | 'trait Quiet {\nboolean quiet = quieten()\nboolean quieten() { startsApplication = false; true }\n}' | ''                                               || [STARTS_NOT_READ] | null
        'its constructor sets it by a name worked out'                       | "implements ${APPLICATION}"              | ''                                                                             | "TailCommand() { this.\"\${'starts' + 'Application'}\" = false }"                       || [STARTS_NOT_READ] | null
        'it has a field of that name, which its constructor sets'            | "implements ${APPLICATION}"              | ''                                                                             | 'private boolean startsApplication\nTailCommand() { startsApplication = false }'        || []                | true
        'it has a field of that name, which its constructor sets without the setter' | "implements ${APPLICATION}"      | ''                                                                             | 'private boolean startsApplication\nTailCommand() { this.@startsApplication = false }'  || []                | true
        'it has a field of that name with a value, which its constructor sets again' | "implements ${APPLICATION}"      | ''                                                                             | 'private boolean startsApplication = false\nTailCommand() { startsApplication = false }' || []               | true
        'it extends a class that has it, has a trait with fields, and sets it in its constructor' | 'extends FileCommand implements Skipping' | "trait Skipping { boolean skipBootstrap = true }\nabstract class FileCommand implements ${APPLICATION}, Skipping { }" | 'TailCommand() { startsApplication = false }' || [] | false
    }

    @Unroll
    def "readsInput of GrailsTool is not a field of the same name that the tool declares and sets: #how"() {
        when:
        ToolCompilation compiled = compile('ImportTool', """
class ImportTool implements ${APPLICATION} {
    String description = 'Imports'
    private boolean readsInput
    ImportTool() { ${statement} }
    ${HANDLE}
}
""")

        then: 'the tool does not read what is typed, as it says when it is made'
        compiled.errors.isEmpty()
        !compiled.descriptor('example.ImportTool').containsKey('readsInput')
        !madeReadsInput(compiled, 'example.ImportTool')

        where:
        how                       | statement
        'with its name'           | 'readsInput = true'
        'without the setter'      | 'this.@readsInput = true'
    }

    @Unroll
    def "of the deprecated ApplicationCommand only the accessors of applicationContext are read as doing nothing else: #call"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements org.apache.grails.core.cli.ApplicationCommand {
    String name = 'say-hello'
    GreetCommand() {
        ${call}
    }
    ${HANDLE}
}
""")

        then: 'a command whose name is not known gets no descriptor, and keeps its registration'
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        registered(compiled) == ['example.GreetCommand']

        where:
        call                                        || recorded
        'Object context = getApplicationContext()'  || 'say-hello'
        'setApplicationContext(null)'               || 'say-hello'
        'String described = getDescription()'       || null
    }

    @Unroll
    def "of a command that extends a class compiled before, a method of that class is not read: #how"() {
        given: 'the class it extends, compiled on its own'
        ToolCompilation base = compile('OldNameCommand', "abstract class OldNameCommand implements ${APPLICATION} { void prepare() { } }")

        when: 'whether it starts the application is said by a method, which what is made does not change'
        ToolCompilation compiled = compile('ImportDataCommand', """
class ImportDataCommand extends OldNameCommand {
    String name = 'import-data'
    boolean isStartsApplication() { true }
    ImportDataCommand() { ${statement} }
    ${HANDLE}
}
""", [base.classes])

        then:
        base.errors.isEmpty()
        compiled.errors.isEmpty()
        recordedName(compiled, 'example.ImportDataCommand') == recorded

        where:
        how                                  | statement    || recorded
        'the constructor calls nothing'      | ''           || 'import-data'
        'the constructor calls one of them'  | 'prepare()'  || null
    }

    def "a method imported statically is code that is not read: it cannot set the name, and can reach the command once the command was handed out"() {
        given:
        Closure<String> source = { String statement ->
            """
import static java.lang.Math.max
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    GreetCommand() {
        name = 'other'
        ${statement}
    }
    ${HANDLE}
}
""".toString()
        }

        expect:
        recordedName(compile('GreetCommand', source('int most = max(1, 2)'))) == 'other'
        recordedName(compile('GreetCommand', source("Closure<String> text = { 'x' }\nint most = max(1, 2)"))) == null
    }

    @Unroll
    def "the methods a constructor calls are read to a depth of sixteen, and up to 256 calls for a property: #how"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    ${members}
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        madeName(compiled) == 'other'

        where:
        how                                    | members                                    || recorded
        'a chain of sixteen calls sets it'     | chain(16)                                  || 'other'
        'a chain of seventeen calls sets it'   | chain(17)                                  || null
        '255 calls set it'                     | "GreetCommand() { level7() }\n${tree(7)}"  || 'other'
        '511 calls set it'                     | "GreetCommand() { level8() }\n${tree(8)}"  || null
    }

    @Unroll
    def "a trait compiled with the command gives its fields their values with code that counts as calls read: #how"() {
        when:
        ToolCompilation compiled = compile('GreetCommand', """
trait Skipping { boolean skipBootstrap = true }
class GreetCommand implements ${APPLICATION}${traits} {
    String name = 'say-hello'
    private final String marker = ${calls}
    ${tree(7)}
    ${HANDLE}
}
""")

        then:
        compiled.errors.isEmpty()
        recordedName(compiled) == recorded
        madeName(compiled) == 'other'

        where:
        how                                           | traits       | calls                  || recorded
        '254 calls before the trait'                  | ', Skipping' | 'level6() + level6()'  || 'other'
        '256 calls, and no trait'                     | ''           | 'level7() + level0()'  || 'other'
        '256 calls before the trait'                  | ', Skipping' | 'level7() + level0()'  || null
    }

    // the source of a command whose constructor sets the name, runs the statement, and then what is given
    private static String handing(String members, String statement, String after) {
        """
class GreetCommand implements ${APPLICATION} {
    String name = 'say-hello'
    String other = 'x'
    ${members}
    GreetCommand() {
        name = 'other'
        ${statement}
        ${after}
    }
    ${HANDLE}
}
"""
    }

    // a constructor that calls a method that calls the next, of which the last sets the name
    private static String chain(int length) {
        List<String> methods = (1..<length).collect { int step -> "private void step${step}() { step${step + 1}() }".toString() }
        methods << "private void step${length}() { name = 'other' }".toString()
        "GreetCommand() { step1() }\n" + methods.join('\n')
    }

    // methods that each call the one below twice, down to one that sets the name: calling level n is 2^(n+1) - 1 calls
    private static String tree(int depth) {
        List<String> methods = ["private String level0() { name = 'other'; 'x' }"]
        for (int level = 1; level <= depth; level++) {
            methods << "private String level${level}() { level${level - 1}() + level${level - 1}() }".toString()
        }
        methods.join('\n')
    }

    // compiles the source to classes, in a directory of its own
    private ToolCompilation compile(String className, String source, List<File> classpath = []) {
        compilations++
        ToolCompilation.compile(new File(dir, "${compilations}"), "src/cli/groovy/example/${className}.groovy", source, classpath,
                WarningMessage.LIKELY_ERRORS, Phases.ALL)
    }

    // the name the descriptor of the tool records, or null when the tool gets none
    private static String recordedName(ToolCompilation compiled, String className = 'example.GreetCommand') {
        compiled.descriptor(className)?.name
    }

    private static List<String> registered(ToolCompilation compiled) {
        Properties factories = new Properties()
        new File(compiled.classes, CommandFactoriesTransformation.CLI_FACTORIES_LOCATION).withInputStream { factories.load(it) }
        factories.getProperty(GrailsTool.name).tokenize(',').sort()
    }

    // the name a compiled tool has when it is made, as the registry of tools makes it
    private static String madeName(ToolCompilation compiled, String className = 'example.GreetCommand') {
        withMade(compiled, className) { GrailsTool tool -> tool.name }
    }

    private static boolean madeStartsApplication(ToolCompilation compiled, String className) {
        withMade(compiled, className) { GrailsTool tool -> ((ApplicationTool) tool).startsApplication }
    }

    private static boolean madeReadsInput(ToolCompilation compiled, String className) {
        withMade(compiled, className) { GrailsTool tool -> tool.readsInput }
    }

    private static <T> T withMade(ToolCompilation compiled, String className, Closure<T> reading) {
        new URLClassLoader([compiled.classes.toURI().toURL()] as URL[], GrailsTool.classLoader).withCloseable { URLClassLoader loader ->
            reading.call((GrailsTool) loader.loadClass(className).getDeclaredConstructor().newInstance())
        }
    }
}
