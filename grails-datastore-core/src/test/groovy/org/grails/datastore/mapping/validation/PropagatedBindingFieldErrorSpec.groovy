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
package org.grails.datastore.mapping.validation

import org.springframework.validation.Errors
import org.springframework.validation.FieldError
import spock.lang.Specification

class PropagatedBindingFieldErrorSpec extends Specification {

    void 'active check tracks child error state, detachment, index position, map key, and cycles'() {
        given:
        def child = new ErrorHolder()
        child.errors.addError(new FieldError('child', 'amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid'))
        def parent = new ParentHolder(child: child, list: [child], map: [a: child], arr: [child] as ErrorHolder[])

        def directError = new PropagatedBindingFieldError(
                'parent', 'child.amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                child, 'amount', 'child', false)
        def listError = new PropagatedBindingFieldError(
                'parent', 'list[0].amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                child, 'amount', 'list', false)
        def mapError = new PropagatedBindingFieldError(
                'parent', "map['a'].amount", 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                child, 'amount', 'map', false)
        def arrayError = new PropagatedBindingFieldError(
                'parent', 'arr[0].amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                child, 'amount', 'arr', false)

        expect: 'all propagated errors are active while child is attached at the expected position and invalid'
        directError.isStillActiveOn(parent)
        listError.isStillActiveOn(parent)
        mapError.isStillActiveOn(parent)
        arrayError.isStillActiveOn(parent)

        when: 'child is moved in list, replaced on property, removed from map, and replaced in array'
        def other = new ErrorHolder()
        parent.child = other
        parent.list = [other, child]
        parent.map = [b: child]
        parent.arr = [other] as ErrorHolder[]

        then: 'propagated errors become inactive because child is no longer at the recorded location'
        !directError.isStillActiveOn(parent)
        !listError.isStillActiveOn(parent)
        !mapError.isStillActiveOn(parent)
        !arrayError.isStillActiveOn(parent)

        when: 'child is reattached at original location and its binding error is cleared'
        parent.child = child
        child.errors = new ValidationErrors(child)

        then: 'propagated error is no longer active'
        !directError.isStillActiveOn(parent)
    }

    void 'active check traverses plain intermediate wrapper objects and breaks reference cycles safely'() {
        given:
        def leaf = new ErrorHolder()
        leaf.errors.addError(new FieldError('leaf', 'amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid'))
        def plainWrapper = new PlainWrapper(leaf: leaf)
        def root = new RootHolder(wrapper: plainWrapper)
        def nestedError = new PropagatedBindingFieldError(
                'root', 'wrapper.leaf.amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                leaf, 'amount', 'wrapper', false)

        expect:
        nestedError.isStillActiveOn(root)

        when: 'plain wrapper is replaced'
        root.wrapper = new PlainWrapper(leaf: new ErrorHolder())

        then:
        !nestedError.isStillActiveOn(root)

        when: 'a cycle exists between two PropagatedBindingFieldErrors'
        def a = new ErrorHolder()
        def b = new ErrorHolder()
        a.peer = b
        b.peer = a
        def aErr = new PropagatedBindingFieldError(
                'a', 'peer.amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                b, 'peer.amount', 'peer', false)
        def bErr = new PropagatedBindingFieldError(
                'b', 'peer.amount', 'bad', true, ['typeMismatch'] as String[], null, 'Invalid',
                a, 'peer.amount', 'peer', false)
        a.errors.addError(aErr)
        b.errors.addError(bErr)

        then: 'cycle terminates cleanly without StackOverflowError'
        !aErr.isStillActiveOn(a)
    }

    static class ErrorHolder {
        Errors errors = new ValidationErrors(this)
        ErrorHolder peer
    }

    static class ParentHolder {
        ErrorHolder child
        List<ErrorHolder> list
        Map<String, ErrorHolder> map
        ErrorHolder[] arr
    }

    static class PlainWrapper {
        ErrorHolder leaf
    }

    static class RootHolder {
        PlainWrapper wrapper
    }
}
