package eu.dataspace.connector.extension.policy;

import org.eclipse.edc.participant.spi.ParticipantAgent;
import org.eclipse.edc.participant.spi.ParticipantAgentPolicyContext;
import org.eclipse.edc.policy.engine.spi.PolicyContextImpl;
import org.eclipse.edc.policy.model.Operator;
import org.eclipse.edc.policy.model.Permission;
import org.eclipse.edc.policy.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ArgumentsProvider;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static java.time.temporal.ChronoUnit.MILLIS;
import static java.util.Collections.emptyMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.eclipse.edc.junit.assertions.AbstractResultAssert.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TimeIntervalPolicyFunctionTest {

    private final Supplier<Instant> clock = mock();
    private final TestPolicyContext context = new TestPolicyContext();
    private final Permission permission = Permission.Builder.newInstance().build();
    private final TimeIntervalPolicyFunction<Rule, ParticipantAgentPolicyContext> function =
            new TimeIntervalPolicyFunction<>(clock);

    @ParameterizedTest
    @ArgumentsSource(ValidConditions.class)
    void shouldSucceed_whenConditionIsMet(Instant now, Operator operator, Instant policyTime) {
        when(clock.get()).thenReturn(now);

        var result = function.evaluate(operator, policyTime.toString(), permission, context);

        assertThat(result).isTrue();
        assertThat(context.hasProblems()).isFalse();
    }

    @ParameterizedTest
    @ArgumentsSource(InvalidConditions.class)
    void shouldFail_whenConditionIsUnmet(Instant now, Operator operator, Instant policyTime) {
        when(clock.get()).thenReturn(now);

        var result = function.evaluate(operator, policyTime.toString(), permission, context);

        assertThat(result).isFalse();
        assertThat(context.getProblems()).anyMatch(it -> it.contains("does not satisfy"));
    }

    @Test
    void shouldCompareInstants_whenOffsetsDiffer() {
        when(clock.get()).thenReturn(Instant.parse("2027-01-01T00:00:00Z"));

        assertThat(function.evaluate(Operator.EQ, "2027-01-01T01:00:00+01:00", permission, context)).isTrue();
        assertThat(function.evaluate(Operator.LT, "2027-01-01T00:30:00-01:00", permission, context)).isTrue();
    }

    @Test
    void shouldFail_whenRightValueIsNotAnInstant() {
        var result = function.evaluate(Operator.EQ, "any", permission, context);

        assertThat(result).isFalse();
        assertThat(context.getProblems()).anyMatch(it -> it.contains("Right operand must be one RFC 3339 instant"));
    }

    @Test
    void shouldFail_whenRightValueHasNoOffset() {
        var result = function.evaluate(Operator.LT, "2027-01-01T00:00:00", permission, context);

        assertThat(result).isFalse();
        assertThat(context.getProblems()).anyMatch(it -> it.contains("Right operand must be one RFC 3339 instant"));
    }

    @Test
    void shouldFail_whenRightValueIsNotAString() {
        var result = function.evaluate(Operator.LT, List.of("2027-01-01T00:00:00Z"), permission, context);

        assertThat(result).isFalse();
        assertThat(context.getProblems()).anyMatch(it -> it.contains("Right operand must be one RFC 3339 instant"));
    }

    @ParameterizedTest
    @EnumSource(value = Operator.class, names = {"EQ", "NEQ", "LT", "LEQ", "GT", "GEQ"}, mode = EnumSource.Mode.EXCLUDE)
    void shouldFail_whenOperatorIsNotSupported(Operator operator) {
        var result = function.evaluate(operator, Instant.now().toString(), permission, context);

        assertThat(result).isFalse();
        assertThat(context.getProblems()).anyMatch(it -> it.contains("Unsupported operator"));
    }

    @Test
    void validate_shouldSucceed_whenConstraintFollowsProfile() {
        assertThat(function.validate(Operator.LT, "2027-01-01T00:00:00Z", permission)).isSucceeded();
        assertThat(function.validate(Operator.GEQ, "2027-01-01T00:00:00.123+02:00", permission)).isSucceeded();
    }

    @Test
    void validate_shouldFail_whenConstraintDoesNotFollowProfile() {
        assertThat(function.validate(Operator.IS_ANY_OF, "2027-01-01T00:00:00Z", permission)).isFailed();
        assertThat(function.validate(Operator.LT, "2027-01-01", permission)).isFailed();
        assertThat(function.validate(Operator.LT, 1798761600, permission)).isFailed();
    }

    private static class ValidConditions implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext extensionContext) {
            var now = Instant.now();
            return Stream.of(
                    arguments(now, Operator.EQ, now),
                    arguments(now, Operator.NEQ, now.plus(1, MILLIS)),
                    arguments(now, Operator.GT, now.minus(1, MILLIS)),
                    arguments(now, Operator.GEQ, now),
                    arguments(now, Operator.GEQ, now.minus(1, MILLIS)),
                    arguments(now, Operator.LT, now.plus(1, MILLIS)),
                    arguments(now, Operator.LEQ, now),
                    arguments(now, Operator.LEQ, now.plus(1, MILLIS))
            );
        }
    }

    private static class InvalidConditions implements ArgumentsProvider {

        @Override
        public Stream<? extends Arguments> provideArguments(ExtensionContext extensionContext) {
            var now = Instant.now();
            return Stream.of(
                    arguments(now, Operator.EQ, now.plus(1, MILLIS)),
                    arguments(now, Operator.NEQ, now),
                    arguments(now, Operator.GT, now),
                    arguments(now, Operator.GEQ, now.plus(1, MILLIS)),
                    arguments(now, Operator.LT, now),
                    arguments(now, Operator.LEQ, now.minus(1, MILLIS))
            );
        }
    }

    private static class TestPolicyContext extends PolicyContextImpl implements ParticipantAgentPolicyContext {

        private final ParticipantAgent participantAgent = new ParticipantAgent("any", emptyMap(), emptyMap());

        @Override
        public ParticipantAgent participantAgent() {
            return participantAgent;
        }

        @Override
        public String scope() {
            return "test";
        }
    }
}
