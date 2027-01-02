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
package org.apache.grails.core.testing.support

import groovy.transform.CompileStatic
import spock.lang.Specification

/**
 * The blocks are compiled statically, so that the dynamic dispatch of the specification constructs no throwables
 * of its own while they run.
 */
class ConstructedThrowablesSpec extends Specification {

    void 'counts the throwables the block constructs, thrown or not, by type and supertype'() {
        when:
        ConstructedThrowables constructed = threeConstructed()

        then:
        constructed.count == 3
        constructed.count(IllegalStateException) == 1
        constructed.count(IllegalArgumentException) == 1
        constructed.count(RuntimeException) == 3
        constructed.count(Error) == 0
        constructed.countsByType.keySet() == [IllegalStateException.name, IllegalArgumentException.name, UnsupportedOperationException.name] as Set
        constructed.countsByType.values().every { it == 1L }
    }

    void 'describes each throwable with its message and the frames that constructed it'() {
        when:
        ConstructedThrowables constructed = oneConstructed()

        then:
        constructed.descriptions.size() == 1
        constructed.descriptions[0].startsWith("${IllegalStateException.name}: described")
        constructed.descriptions[0].contains("at ${ConstructedThrowablesSpec.name}.construct:")
        constructed.toString().startsWith('1 throwables constructed')
    }

    void 'leaves out the throwables constructed before and after the block, and on other threads'() {
        when:
        ConstructedThrowables constructed = constructedAroundAndElsewhere()

        then:
        constructed.count(IllegalStateException) == 0
    }

    void 'throws what the block throws'() {
        when:
        failing()

        then:
        IOException e = thrown()
        e.message == 'failed'
    }

    void 'reports that nothing was constructed'() {
        expect:
        nothingConstructed().toString() == 'no throwables constructed'
    }

    @CompileStatic
    private static ConstructedThrowables threeConstructed() {
        ConstructedThrowables.during {
            try {
                throw new IllegalStateException('first')
            }
            catch (IllegalStateException ignored) {
            }
            new IllegalArgumentException('second')
            new UnsupportedOperationException('third')
        }
    }

    @CompileStatic
    private static ConstructedThrowables oneConstructed() {
        ConstructedThrowables.during {
            construct()
        }
    }

    @CompileStatic
    private static ConstructedThrowables constructedAroundAndElsewhere() {
        new IllegalStateException('before')
        ConstructedThrowables constructed = ConstructedThrowables.during {
            Thread other = new Thread({ new IllegalStateException('elsewhere') } as Runnable)
            other.start()
            other.join()
        }
        new IllegalStateException('after')
        constructed
    }

    @CompileStatic
    private static void failing() {
        ConstructedThrowables.during {
            throw new IOException('failed')
        }
    }

    @CompileStatic
    private static ConstructedThrowables nothingConstructed() {
        ConstructedThrowables.during {
        }
    }

    @CompileStatic
    private static void construct() {
        new IllegalStateException('described')
    }
}
