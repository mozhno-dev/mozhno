package dev.mozhno.client;

import dev.mozhno.ContextType;
import dev.mozhno.contexts.ContextDefinition;
import dev.mozhno.flags.Flag;
import dev.mozhno.flags.FlagType;
import dev.mozhno.flags.strategy.FlagStrategy;
import dev.mozhno.segments.SegmentContextRepository.SegmentContextWithName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static dev.mozhno.client.HashUtils.murmurHash32;
import static org.assertj.core.api.Assertions.assertThat;

class FeatureFlagEvaluatorTest {

    private final FeatureFlagEvaluator evaluator = new FeatureFlagEvaluator();

    private Flag flag() {
        Flag flag = new Flag();
        flag.setName("Test Flag");
        flag.setKey("test-flag");
        flag.setFlagType(FlagType.RELEASE);
        flag.setEnabled(true);
        return flag;
    }

    private ContextDefinition contextDef(Integer id, String key, String type) {
        ContextDefinition cd = new ContextDefinition();
        cd.setId(id);
        cd.setContextKey(key);
        cd.setContextType(type);
        return cd;
    }

    private SegmentContextWithName segmentContext(String field, String type, String op, String values) {
        return new SegmentContextWithName(1, 1, field, type, op, values);
    }

    private boolean evaluate(Flag flag, FlagStrategy strategy, Map<String, String> context,
                             Map<Integer, List<SegmentContextWithName>> segmentContextsMap,
                             Map<Integer, ContextDefinition> contextDefMap) {
        return evaluator.evaluateFlag(flag, strategy, context, segmentContextsMap, contextDefMap);
    }

    @Test
    void disabledFlagWithoutStrategy_shouldReturnFalse() {
        Flag flag = flag();
        flag.setEnabled(false);

        assertThat(evaluate(flag, null, Map.of(), Collections.emptyMap(), Collections.emptyMap())).isFalse();
    }

    @Test
    void disabledFlagWithEnabledStrategy_shouldUseStrategyState() {
        Flag flag = flag();
        flag.setEnabled(false);
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);

        assertThat(evaluate(flag, s, Map.of(), Collections.emptyMap(), Collections.emptyMap())).isTrue();
    }

    @Test
    void disabledStrategy_shouldReturnFalse() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(false);

        assertThat(evaluate(flag(), s, Map.of(), Collections.emptyMap(), Collections.emptyMap())).isFalse();
    }

    @Test
    void noStrategy_shouldUseFlagEnabled() {
        assertThat(evaluate(flag(), null, Map.of(), Collections.emptyMap(), Collections.emptyMap())).isTrue();
    }

    @Test
    void directOnly_allMatch_shouldReturnTrue() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"), Collections.emptyMap(), Map.of(10, cd))).isTrue();
    }

    @Test
    void directOnly_missingContextField_shouldReturnFalse() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");

        assertThat(evaluate(flag(), s, Map.of(), Collections.emptyMap(), Map.of(10, cd))).isFalse();
    }

    @Test
    void segmentOnly_match_shouldReturnTrue() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(
            1, List.of(segmentContext("userId", ContextType.STRING.getValue(), "in", "user-100")));

        assertThat(evaluate(flag(), s, Map.of("userId", "user-100"), segMap, Collections.emptyMap())).isTrue();
    }

    @Test
    void segmentOnly_noMatch_shouldReturnFalse() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(
            1, List.of(segmentContext("userId", ContextType.STRING.getValue(), "in", "user-100")));

        assertThat(evaluate(flag(), s, Map.of("userId", "other"), segMap, Collections.emptyMap())).isFalse();
    }

    @Test
    void segmentOnly_emptySegment_shouldNotMatchAnyUser() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(1, Collections.emptyList());

        assertThat(evaluate(flag(), s, Map.of(), segMap, Collections.emptyMap())).isFalse();
    }

    @Test
    void segmentOnly_missingSegmentFromMap_shouldNotMatchAnyUser() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(999));

        assertThat(evaluate(flag(), s, Map.of(), Collections.emptyMap(), Collections.emptyMap())).isFalse();
    }

    @Test
    void directAndSegment_emptySegment_directMatches_shouldReturnTrue() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(1, Collections.emptyList());

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"), segMap, Map.of(10, cd))).isTrue();
    }

    @Test
    void directAndSegment_emptySegment_directMismatch_shouldReturnFalse() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(1, Collections.emptyList());

        assertThat(evaluate(flag(), s, Map.of("plan", "free"), segMap, Map.of(10, cd))).isFalse();
    }

    @Test
    void directAndSegment_directMatchesSegmentDoesNot_shouldReturnTrue() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(
            1, List.of(segmentContext("userId", ContextType.STRING.getValue(), "in", "user-100")));

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"), segMap, Map.of(10, cd))).isTrue();
    }

    @Test
    void directAndSegment_segmentMatchesDirectDoesNot_shouldReturnTrue() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(
            1, List.of(segmentContext("userId", ContextType.STRING.getValue(), "in", "user-100")));

        assertThat(evaluate(flag(), s, Map.of("userId", "user-100"), segMap, Map.of(10, cd))).isTrue();
    }

    @Test
    void directAndSegment_neitherMatches_shouldReturnFalse() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setSegmentIds(List.of(1));
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");
        Map<Integer, List<SegmentContextWithName>> segMap = Map.of(
            1, List.of(segmentContext("userId", ContextType.STRING.getValue(), "in", "user-100")));

        assertThat(evaluate(flag(), s, Map.of("userId", "other"), segMap, Map.of(10, cd))).isFalse();
    }

    @Test
    void percentage_100_shouldReturnTrueAfterTargeting() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(100.0);
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"), Collections.emptyMap(), Map.of(10, cd))).isTrue();
    }

    @Test
    void percentage_0_shouldReturnFalseAfterTargeting() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(0.0);
        s.setContextValuesJson("[{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}]");

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"), Collections.emptyMap(), Map.of(10, cd))).isFalse();
    }

    @Test
    void percentage_bucket_shouldMatchHashDistribution() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(74.0);

        Flag flag = flag();
        int hash = Math.abs(murmurHash32((flag.getKey() + "user-1").getBytes(StandardCharsets.UTF_8)) % 100);
        boolean expected = hash < 74;

        assertThat(evaluate(flag, s, Map.of("userId", "user-1"), Collections.emptyMap(), Collections.emptyMap()))
            .isEqualTo(expected);
    }

    @Test
    void percentage_anonymousId_shouldBeUsedWhenUserIdAndSessionIdMissing() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(50.0);

        Flag flag = flag();
        int hash = Math.abs(murmurHash32((flag.getKey() + "anon-1").getBytes(StandardCharsets.UTF_8)) % 100);
        boolean expected = hash < 50;

        assertThat(evaluate(flag, s, Map.of("anonymousId", "anon-1"), Collections.emptyMap(), Collections.emptyMap()))
            .isEqualTo(expected);
    }

    @Test
    void percentage_bucket_shouldMatchSharedReferenceVector() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(66.0);

        // seed "test-flag" + "anon-1" → bucket 65 (shared with Java/JS SDKs)
        assertThat(evaluate(flag(), s, Map.of("anonymousId", "anon-1"), Collections.emptyMap(), Collections.emptyMap()))
            .isTrue();
    }

    @Test
    void percentage_fractional_shouldTruncateToInt() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setPercentage(50.5);

        // seed "test-flag" + "56" в†’ bucket 50; intValue(50.5) == 50 в†’ 50 < 50 is false
        assertThat(evaluate(flag(), s, Map.of("userId", "56"), Collections.emptyMap(), Collections.emptyMap()))
            .isFalse();
    }

    @Test
    void malformedDirectConstraints_shouldFailClosed() {
        ContextDefinition cd = contextDef(10, "plan", ContextType.STRING.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("not valid json");

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"),
            Collections.emptyMap(), Map.of(10, cd))).isFalse();
    }

    @Test
    void nonArrayDirectConstraints_shouldFailClosed() {
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("{\"cd\":10,\"op\":\"in\",\"val\":\"premium\"}");

        assertThat(evaluate(flag(), s, Map.of("plan", "premium"),
            Collections.emptyMap(), Collections.emptyMap())).isFalse();
    }

    @Test
    void invalidNumberComparison_shouldFailClosed() {
        ContextDefinition cd = contextDef(11, "age", ContextType.NUMBER.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("[{\"cd\":11,\"op\":\"gt\",\"val\":\"18\"}]");

        assertThat(evaluate(flag(), s, Map.of("age", "not-a-number"),
            Collections.emptyMap(), Map.of(11, cd))).isFalse();
        assertThat(evaluate(flag(), s, Map.of("age", "21"),
            Collections.emptyMap(), Map.of(11, cd))).isTrue();
    }

    @Test
    void nonFiniteNumberComparison_shouldFailClosed() {
        ContextDefinition cd = contextDef(13, "score", ContextType.NUMBER.getValue());
        for (String op : new String[]{"eq", "ne", "gt", "gte", "lt", "lte"}) {
            FlagStrategy s = new FlagStrategy();
            s.setEnabled(true);
            s.setContextValuesJson("[{\"cd\":13,\"op\":\"" + op + "\",\"val\":\"10\"}]");
            assertThat(evaluate(flag(), s, Map.of("score", "NaN"),
                Collections.emptyMap(), Map.of(13, cd))).isFalse();
            assertThat(evaluate(flag(), s, Map.of("score", "Infinity"),
                Collections.emptyMap(), Map.of(13, cd))).isFalse();
        }
    }

    @Test
    void invalidTimeComparison_shouldFailClosedForLteAndGte() {
        ContextDefinition cd = contextDef(12, "createdAt", ContextType.TIME.getValue());
        FlagStrategy s = new FlagStrategy();
        s.setEnabled(true);
        s.setContextValuesJson("[{\"cd\":12,\"op\":\"lte\",\"val\":\"2025-01-01T00:00:00Z\"}]");

        assertThat(evaluate(flag(), s, Map.of("createdAt", "not-a-timestamp"),
            Collections.emptyMap(), Map.of(12, cd))).isFalse();
        assertThat(evaluate(flag(), s, Map.of("createdAt", "2024-06-01T00:00:00Z"),
            Collections.emptyMap(), Map.of(12, cd))).isTrue();
    }
}
