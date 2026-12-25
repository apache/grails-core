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
package org.grails.datastore.gorm.query.transform;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.codehaus.groovy.ast.CodeVisitorSupport;
import org.codehaus.groovy.ast.DynamicVariable;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;

import org.grails.datastore.gorm.query.criteria.AbstractDetachedCriteria;
import org.grails.datastore.mapping.query.api.Criteria;

/**
 * Sends the criteria calls of an {@code of} block to the criteria that the block builds.
 *
 * <p>The calls that the transformation generated, whose receiver is a variable of its own named this, get the delegate of
 * their closure as their receiver, also in the block of a disjunction inside it. The delegate is asked from the closure
 * with a call and not read from a variable named delegate, which a variable of the application of that name would take
 * the place of; only a variable named getDelegate could now.</p>
 *
 * <p>In the {@code @Where} of a data service, the same goes for a call the application wrote without a receiver, when it
 * is one of {@link #CRITERIA_METHODS}: the static compilation would take it for a call of the enclosing query. A where query that is not of a data
 * service finds the criteria of the block through the delegates of its closures, so its calls stay as written, as does
 * any other call the application wrote, a this included.</p>
 */
final class CriteriaCallReceiver extends CodeVisitorSupport {

    /**
     * The methods of a criteria, {@code add}, the getters of the lists that hold the query, and every method of a detached
     * criteria that returns a criteria, which are those that build the query. A method that runs the query or reads from it is left out, so that a method of a
     * data service of the same name is still called.
     */
    static final Set<String> CRITERIA_METHODS = Stream.concat(
            Stream.concat(Arrays.stream(Criteria.class.getMethods()),
                    Arrays.stream(AbstractDetachedCriteria.class.getMethods())
                            .filter(method -> Criteria.class.isAssignableFrom(method.getReturnType())))
                    .map(Method::getName),
            Stream.of("add", "getCriteria", "getProjectionList")).collect(Collectors.toUnmodifiableSet());

    /** The properties of the same lists, which an application can add to as well. */
    private static final Set<String> QUERY_PROPERTIES = Set.of("criteria", "projectionList");

    private final Set<Expression> generatedReceivers;
    private final boolean applicationCalls;
    private final Set<String> methodParameterNames;
    private final List<VariableExpression> listsTakenAsValues = new ArrayList<>();

    /**
     * @param methodParameterNames the parameters of the data service method, which the closure reads by name and which a
     *                             list of the criteria of the same name does not take the place of
     */
    CriteriaCallReceiver(Set<Expression> generatedReceivers, boolean applicationCalls, Set<String> methodParameterNames) {
        this.generatedReceivers = generatedReceivers;
        this.applicationCalls = applicationCalls;
        this.methodParameterNames = methodParameterNames;
    }

    @Override
    public void visitMethodCallExpression(MethodCallExpression call) {
        Expression receiver = call.getObjectExpression();
        if (generatedReceivers.contains(receiver) ||
                (applicationCalls && call.isImplicitThis() && CRITERIA_METHODS.contains(call.getMethodAsString()))) {
            call.setObjectExpression(delegateOfClosure());
            call.setImplicitThis(false);
        } else if (applicationCalls && receiver instanceof VariableExpression variable && isQueryList(variable)) {
            call.setObjectExpression(new PropertyExpression(delegateOfClosure(), variable.getName()));
        }
        super.visitMethodCallExpression(call);
    }

    /**
     * The uses, in a data service, of the criteria or projection list as a value, such as {@code def all = criteria}: such
     * a use cannot be sent to the block, and would be the list of the enclosing query, so the caller refuses it.
     */
    List<VariableExpression> getListsTakenAsValues() {
        return listsTakenAsValues;
    }

    @Override
    public void visitVariableExpression(VariableExpression expression) {
        if (applicationCalls && isQueryList(expression)) {
            listsTakenAsValues.add(expression);
        }
    }

    private boolean isQueryList(VariableExpression variable) {
        return variable.getAccessedVariable() instanceof DynamicVariable && QUERY_PROPERTIES.contains(variable.getName()) &&
                !methodParameterNames.contains(variable.getName());
    }

    /** getDelegate() is a call on the closure, so a variable of the application named delegate cannot take its place. */
    private static MethodCallExpression delegateOfClosure() {
        // the call stays an implicit this call, which the static compilation types as the delegate that build declares
        return new MethodCallExpression(new VariableExpression("this"), "getDelegate", new ArgumentListExpression());
    }
}
