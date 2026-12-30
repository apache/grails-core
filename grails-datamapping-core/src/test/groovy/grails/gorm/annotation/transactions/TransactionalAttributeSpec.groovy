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
package grails.gorm.annotation.transactions

import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.DefaultTransactionDefinition
import spock.lang.Specification

import org.grails.datastore.gorm.GormRegistry
import org.grails.datastore.mapping.transactions.TransactionCapableDatastore

/**
 * What the methods woven by {@code @Transactional}, {@code @ReadOnly} and {@code @Rollback} ask of the
 * transaction manager.
 */
class TransactionalAttributeSpec extends Specification {

    TransactionStatus status = Mock(TransactionStatus)
    List<TransactionDefinition> definitions = []
    PlatformTransactionManager transactionManager = Mock(PlatformTransactionManager) {
        getTransaction(_) >> { TransactionDefinition definition ->
            definitions << definition
            status
        }
    }

    void cleanup() {
        GormRegistry.instance.reset()
    }

    void 'the definition of a method has the settings of its annotation on every call'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Propagation

class ConfiguredService {

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.SERIALIZABLE, timeout = 42,
            noRollbackFor = [IllegalArgumentException], rollbackForClassName = 'java.io.IOException')
    String configured() { 'configured' }
}
ConfiguredService
''')

        when:
        def results = [service.configured(), service.configured()]

        then:
        results == ['configured', 'configured']
        definitions.size() == 2
        !definitions[0].is(definitions[1])
        definitions.every {
            it.name == 'ConfiguredService.configured' &&
                    it.propagationBehavior == TransactionDefinition.PROPAGATION_REQUIRES_NEW &&
                    it.isolationLevel == TransactionDefinition.ISOLATION_SERIALIZABLE &&
                    it.timeout == 42 &&
                    !it.readOnly
        }
    }

    void 'the rollback rules of the annotation decide what happens for #thrownException.class.simpleName, on every call'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional

class RuledService {

    @Transactional(noRollbackFor = [IllegalArgumentException], rollbackForClassName = 'java.io.IOException')
    void fail(Throwable e) { throw e }
}
RuledService
''')

        when:
        def caught = (1..2).collect {
            try {
                service.fail(thrownException)
            } catch (Throwable e) {
                return e
            }
        }

        then:
        caught.every { it.is(thrownException) }
        commits * transactionManager.commit(status)
        rollbacks * transactionManager.rollback(status)

        where:
        thrownException                || commits | rollbacks
        new IllegalArgumentException() || 2       | 0
        new IOException()              || 0       | 2
    }

    void 'a change that the transaction manager makes to a definition does not reach the next call'() {
        given:
        def timeouts = []
        def service = newService('''
import grails.gorm.transactions.Transactional

class TimedService {
    @Transactional(timeout = 5)
    void work() {}
}
TimedService
''')

        when:
        2.times { service.work() }

        then:
        2 * transactionManager.getTransaction(_) >> { DefaultTransactionDefinition definition ->
            timeouts << definition.timeout
            definition.timeout = 42
            status
        }
        timeouts == [5, 5]
    }

    void 'an annotation with invalid settings fails the calls of its own method only'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional

class PartlyInvalidService {
    @Transactional
    String healthy() { 'healthy' }

    @Transactional(rollbackForClassName = '')
    String invalid() { 'never' }
}
PartlyInvalidService
''')

        when:
        service.invalid()

        then:
        thrown(IllegalArgumentException)

        when: 'it is called again'
        service.invalid()

        then: 'it fails in the same way'
        thrown(IllegalArgumentException)

        and:
        service.healthy() == 'healthy'
        definitions*.name == ['PartlyInvalidService.healthy']
    }

    void 'a class can have members with the names that the transform would give to those it adds'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional

class TakenNamesParent {
    String $createTransactionAttribute$2() { 'inherited' }
}
class TakenNamesService extends TakenNamesParent {

    static String $transactionAttribute$3 = 'field'

    static String $createTransactionAttribute$0() { 'method' }

    String $createTransactionAttribute$1(String value = 'default') { value }

    @Transactional(timeout = 5)
    String first() { 'first' }

    @Transactional(timeout = 6)
    String second() { 'second' }
}
TakenNamesService
''')

        expect:
        service.first() == 'first'
        service.second() == 'second'
        definitions*.timeout == [5, 6]
        service.$createTransactionAttribute$0() == 'method'
        service.$createTransactionAttribute$1() == 'default'
        service.$createTransactionAttribute$2() == 'inherited'
        service.$transactionAttribute$3 == 'field'
    }

    void 'every method has an attribute of its own, overloads included'() {
        given:
        def service = newService('''
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional

@Transactional
class OverloadedService {

    @ReadOnly
    String find(int id) { "int $id" }

    @Transactional(timeout = 5)
    String find(String name) { "name $name" }

    String save() { 'saved' }
}
OverloadedService
''')

        when:
        def results = [service.find(1), service.find('a'), service.save()]

        then:
        results == ['int 1', 'name a', 'saved']
        definitions*.name == ['OverloadedService.find', 'OverloadedService.find', 'OverloadedService.save']
        definitions*.readOnly == [true, false, false]
        definitions*.timeout == [-1, 5, -1]
    }

    void 'a subclass and the method it calls in its superclass each use their own attribute'() {
        given:
        def service = newService('''
import grails.gorm.transactions.ReadOnly
import grails.gorm.transactions.Transactional

class ParentService {
    @ReadOnly
    String describe() { 'parent' }
}
class ChildService extends ParentService {
    @Transactional
    String describe() { 'child of ' + super.describe() }
}
ChildService
''')

        expect:
        service.describe() == 'child of parent'
        definitions*.name == ['ChildService.describe', 'ParentService.describe']
        definitions*.readOnly == [false, true]
    }

    void 'a statically compiled generic service returns the values of its methods'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional
import groovy.transform.CompileStatic
import org.springframework.transaction.TransactionStatus

@CompileStatic
@Transactional
class TypedService<T> {
    T echo(T value) { value }
    int add(int a, int b) { a + b }
    void nothing() {}
    TransactionStatus currentStatus() { transactionStatus }
}
TypedService
''')

        when:
        def results = [service.echo('value'), service.add(1, 2), service.nothing(), service.currentStatus()]

        then:
        results == ['value', 3, null, status]
        4 * transactionManager.commit(status)
    }

    void 'a checked exception rolls the transaction back and reaches the caller as it was thrown'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional

class FailingService {
    @Transactional
    void fail() { throw new IOException('checked') }

    @Transactional(noRollbackFor = IOException)
    void failButCommit() { throw new IOException('committed') }
}
FailingService
''')

        when:
        service.fail()

        then:
        def rolledBack = thrown(IOException)
        rolledBack.message == 'checked'
        1 * transactionManager.rollback(status)
        0 * transactionManager.commit(_)

        when:
        service.failButCommit()

        then:
        def committed = thrown(IOException)
        committed.message == 'committed'
        1 * transactionManager.commit(status)
        0 * transactionManager.rollback(_)
    }

    void 'inheritRollbackOnly = false leaves a rollback-only status alone'() {
        given:
        status.isRollbackOnly() >> true
        def service = newService('''
import grails.gorm.transactions.Transactional

class InheritingService {
    @Transactional
    void inheriting() {}

    @Transactional(inheritRollbackOnly = false)
    void notInheriting() {}
}
InheritingService
''')

        when:
        service.inheriting()

        then:
        1 * status.setRollbackOnly()

        when:
        service.notInheriting()

        then:
        0 * status.setRollbackOnly()
    }

    void '@Rollback marks the transaction rollback-only and returns the result'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Rollback

class RolledBackService {
    @Rollback
    String attempt() { 'attempted' }
}
RolledBackService
''')

        when:
        def result = service.attempt()

        then:
        result == 'attempted'
        1 * status.setRollbackOnly()
        1 * transactionManager.commit(status)
    }

    void '@#annotation runs on the transaction manager of the connection, in its scope'() {
        given:
        PlatformTransactionManager booksTransactionManager = Mock()
        GormRegistry.instance.initializeDatastore(Stub(TransactionCapableDatastore))
        GormRegistry.instance.registerDatastore('books', Stub(TransactionCapableDatastore) {
            getTransactionManager() >> booksTransactionManager
        })
        def service = newService("""
import grails.gorm.transactions.*
import org.grails.datastore.gorm.GormRegistry

class BookService {
    @$annotation
    boolean scoped() { GormRegistry.insideConnectionScope() }
}
BookService
""")

        when:
        def scoped = service.scoped()

        then:
        scoped
        !GormRegistry.insideConnectionScope()
        1 * booksTransactionManager.getTransaction({ it.name == 'BookService.scoped' }) >> status
        1 * booksTransactionManager.commit(status)
        0 * transactionManager._

        where:
        annotation << ["Transactional(connection = 'books')", "ReadOnly(connection = 'books')", "Rollback('books')"]
    }

    void 'a method of a service with a datastore attribute runs in a transaction'() {
        given:
        def service = newService('''
import grails.gorm.transactions.Transactional
import org.grails.datastore.mapping.core.connections.MultipleConnectionSourceCapableDatastore

@Transactional(datastore = MultipleConnectionSourceCapableDatastore)
class TypedDatastoreService {
    String update() { 'updated' }
}
TypedDatastoreService
''')

        expect:
        service.update() == 'updated'
        definitions*.name == ['TypedDatastoreService.update']
    }

    void 'a class implementing a trait with a transactional method can be created'() {
        when: 'a trait cannot hold the attribute in a static field, so none is added to it'
        def service = newService('''
import grails.gorm.transactions.Transactional

trait Describing {
    @Transactional
    String describe() { 'described' }
}
class DescribingService implements Describing {
}
DescribingService
''')

        then:
        service != null
    }

    void 'a static initializer of a class can call its transactional methods'() {
        given:
        def (holder, eager) = new GroovyShell().evaluate('''
import grails.gorm.transactions.Transactional
import org.springframework.transaction.PlatformTransactionManager

class ManagerHolder {
    static PlatformTransactionManager current
}

@Transactional
class EagerService {
    static final String RESULT = create()

    private static String create() {
        def service = new EagerService()
        service.transactionManager = ManagerHolder.current
        service.work()
    }

    String work() { 'initialized' }
}
[ManagerHolder, EagerService]
''')
        holder.current = transactionManager

        expect:
        eager.RESULT == 'initialized'
        definitions*.name == ['EagerService.work']
    }

    private Object newService(String source) {
        def service = new GroovyShell().evaluate(source).getDeclaredConstructor().newInstance()
        service.transactionManager = transactionManager
        service
    }
}
