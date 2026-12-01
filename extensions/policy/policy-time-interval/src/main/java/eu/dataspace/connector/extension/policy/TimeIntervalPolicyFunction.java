/*
 * Copyright (c) 2024 Mobility Data Space
 * Copyright (c) 2022 Mercedes-Benz Tech Innovation GmbH
 * Copyright (c) 2021,2022 Contributors to the Eclipse Foundation
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information regarding copyright ownership.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Apache License, Version 2.0 which is available at
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations
 * under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *  Contributors:
 *       sovity GmbH - adaptation and modifications
 *       Think-it GmbH - additional implementation
 *
 */

package eu.dataspace.connector.extension.policy;

import org.eclipse.edc.participant.spi.ParticipantAgentPolicyContext;
import org.eclipse.edc.policy.engine.spi.AtomicConstraintRuleFunction;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Rule;
import org.eclipse.edc.spi.result.Result;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.function.Supplier;

import static org.eclipse.edc.policy.model.Operator.EQ;
import static org.eclipse.edc.policy.model.Operator.GEQ;
import static org.eclipse.edc.policy.model.Operator.GT;
import static org.eclipse.edc.policy.model.Operator.LEQ;
import static org.eclipse.edc.policy.model.Operator.LT;
import static org.eclipse.edc.policy.model.Operator.NEQ;

/**
 * Evaluates the MDS {@code EvaluationTime} constraint, as specified by the MDS ODRL profile 2026/1:
 * satisfied when, and only when, the connector's clock at evaluation compares with the right operand as the operator
 * states.
 * <p>
 * Allowed operators: {@code eq}, {@code neq}, {@code lt}, {@code lteq}, {@code gt}, {@code gteq}.
 * The right operand must be one RFC 3339 instant (a date-time with offset, e.g. {@code 2027-01-01T00:00:00Z}).
 * Instants are compared on the timeline, so the same instant written with different offsets is equal.
 */
public class TimeIntervalPolicyFunction<R extends Rule, C extends ParticipantAgentPolicyContext> implements AtomicConstraintRuleFunction<R, C> {

    private static final Set<Operator> ALLOWED_OPERATORS = Set.of(EQ, NEQ, LT, LEQ, GT, GEQ);
    private static final String PROBLEM_PREFIX = "Failing evaluation of EvaluationTime constraint. ";

    private final Supplier<Instant> clock;

    public TimeIntervalPolicyFunction(Supplier<Instant> clock) {
        this.clock = clock;
    }

    @Override
    public boolean evaluate(Operator operator, Object rightValue, R rule, C context) {
        var validation = parse(operator, rightValue);
        if (validation.failed()) {
            context.reportProblem(PROBLEM_PREFIX + validation.getFailureDetail());
            return false;
        }

        var comparison = clock.get().compareTo(validation.getContent());
        var satisfied = switch (operator) {
            case EQ -> comparison == 0;
            case NEQ -> comparison != 0;
            case LT -> comparison < 0;
            case LEQ -> comparison <= 0;
            case GT -> comparison > 0;
            case GEQ -> comparison >= 0;
            default -> false;
        };

        if (!satisfied) {
            context.reportProblem(PROBLEM_PREFIX + "Evaluation time does not satisfy '%s' %s"
                    .formatted(operator.getOdrlRepresentation(), rightValue));
        }

        return satisfied;
    }

    @Override
    public Result<Void> validate(Operator operator, Object rightValue, R rule) {
        return parse(operator, rightValue).mapEmpty();
    }

    @Override
    public String name() {
        return "MDS EvaluationTime";
    }

    private Result<Instant> parse(Operator operator, Object rightValue) {
        if (!ALLOWED_OPERATORS.contains(operator)) {
            return Result.failure("Unsupported operator: '%s', only 'eq', 'neq', 'lt', 'lteq', 'gt' and 'gteq' are allowed"
                    .formatted(operator.getOdrlRepresentation()));
        }
        if (rightValue instanceof String value) {
            try {
                return Result.success(OffsetDateTime.parse(value).toInstant());
            } catch (DateTimeParseException ignored) {
                // fall through to failure
            }
        }
        return Result.failure("Right operand must be one RFC 3339 instant (e.g. '2027-01-01T00:00:00Z'), but was '%s'"
                .formatted(rightValue));
    }

}
