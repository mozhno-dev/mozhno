package dev.mozhno.client;

import dev.mozhno.CacheNames;
import dev.mozhno.ContextType;
import dev.mozhno.Operator;
import dev.mozhno.contexts.ContextDefinition;
import dev.mozhno.contexts.ContextDefinitionRepository;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import dev.mozhno.flags.Flag;
import dev.mozhno.flags.FlagRepository;
import dev.mozhno.flags.FlagWithStrategy;
import dev.mozhno.flags.strategy.FlagStrategy;
import dev.mozhno.flags.strategy.FlagStrategyRepository;
import dev.mozhno.metrics.FlagMetricRepository;
import dev.mozhno.metrics.AsyncFlagMetricRecorder;
import dev.mozhno.segments.SegmentContextRepository;
import dev.mozhno.segments.SegmentContextRepository.SegmentContextWithName;
import dev.mozhno.exception.BadRequestException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static dev.mozhno.client.FlagConstraintParser.parseStrategyConstraintsStrict;

@Service
public class ClientFlagService {

    private static final FeatureFlagEvaluator evaluator = new FeatureFlagEvaluator();

    private final FlagRepository flagRepository;
    private final FlagStrategyRepository flagStrategyRepository;
    private final SegmentContextRepository segmentContextRepository;
    private final ContextDefinitionRepository contextDefinitionRepository;
    private final FlagMetricRepository flagMetricRepository;
    private final AsyncFlagMetricRecorder asyncMetricRecorder;
    private final ClientProperties clientProperties;

    public ClientFlagService(FlagRepository flagRepository, FlagStrategyRepository flagStrategyRepository,
                             SegmentContextRepository segmentContextRepository,
                             ContextDefinitionRepository contextDefinitionRepository,
                             FlagMetricRepository flagMetricRepository,
                             AsyncFlagMetricRecorder asyncMetricRecorder,
                             ClientProperties clientProperties) {
        this.flagRepository = flagRepository;
        this.flagStrategyRepository = flagStrategyRepository;
        this.segmentContextRepository = segmentContextRepository;
        this.contextDefinitionRepository = contextDefinitionRepository;
        this.flagMetricRepository = flagMetricRepository;
        this.asyncMetricRecorder = asyncMetricRecorder;
        this.clientProperties = clientProperties;
    }

    // NOTE: the strategy last-used timestamp (touchLastUsedAt) is refreshed inside this
    // @Cacheable method, so it only updates on a cache miss (i.e. at most once per
    // cache TTL per project/environment). This is intentional: last-used is an
    // approximate "recently active" heuristic, not an exact per-request counter.
    @Cacheable(value = CacheNames.CLIENT_FLAGS, key = "#projectId + ':' + #environmentId")
    public List<ClientFlagResponse> getFlagsForProject(Integer projectId, Integer environmentId) {
        List<FlagWithStrategy> flags = flagRepository.findByProjectIdWithStrategyForEnvironment(projectId, environmentId);

        List<Integer> strategyIds = new ArrayList<>();
        List<Integer> segmentIds = new ArrayList<>();
        Set<Integer> contextDefIds = new LinkedHashSet<>();
        Set<Integer> invalidStrategyIds = new HashSet<>();
        Map<Integer, List<FlagConstraintParser.StrategyConstraint>> constraintsByStrategy = new LinkedHashMap<>();
        for (FlagWithStrategy fws : flags) {
            FlagStrategy s = fws.strategy();
            if (s != null) {
                strategyIds.add(s.getId());
                if (s.getSegmentIds() != null) {
                    segmentIds.addAll(s.getSegmentIds());
                }
                if (s.getContextValuesJson() != null && !s.getContextValuesJson().isBlank()) {
                    try {
                        List<FlagConstraintParser.StrategyConstraint> parsed =
                            parseStrategyConstraintsStrict(s.getContextValuesJson());
                        constraintsByStrategy.put(s.getId(), parsed);
                        for (FlagConstraintParser.StrategyConstraint sc : parsed) {
                            contextDefIds.add(sc.cd());
                        }
                    } catch (IllegalArgumentException e) {
                        // Malformed constraints must never be exported as an unconstrained rollout.
                        invalidStrategyIds.add(s.getId());
                    }
                }
            }
        }

        flagStrategyRepository.touchLastUsedAt(strategyIds);

        Map<Integer, List<SegmentContextWithName>> segmentContextsMap;
        if (!segmentIds.isEmpty()) {
            List<SegmentContextWithName> allContexts =
                segmentContextRepository.findContextsBySegmentIdsAndProjectId(segmentIds, projectId);
            segmentContextsMap = new LinkedHashMap<>();
            for (SegmentContextWithName ctx : allContexts) {
                segmentContextsMap.computeIfAbsent(ctx.getSegmentId(), k -> new ArrayList<>()).add(ctx);
            }
        } else {
            segmentContextsMap = Collections.emptyMap();
        }

        Map<Integer, ContextDefinition> contextDefMap =
            contextDefinitionRepository.findByIdsAndProjectId(contextDefIds, projectId);

        return flags.stream().map(fws -> {
            Flag flag = fws.flag();
            FlagStrategy s = fws.strategy();

            boolean failClosed = s != null && invalidStrategyIds.contains(s.getId());
            List<ClientFlagResponse.Segment> segmentList = null;
            Map<String, ConstraintMerge> constraintsMerged = new LinkedHashMap<>();

            if (s != null) {
                if (s.getSegmentIds() != null) {
                    segmentList = new ArrayList<>();
                    for (Integer segId : s.getSegmentIds()) {
                        List<SegmentContextWithName> segContexts = segmentContextsMap.getOrDefault(segId, Collections.emptyList());
                        if (segContexts.isEmpty()) {
                            // Missing/foreign segment data cannot be serialized safely.
                            failClosed = true;
                        }
                        List<ClientFlagResponse.Constraint> segConstraints = new ArrayList<>();
                        for (SegmentContextWithName sc : segContexts) {
                            segConstraints.add(new ClientFlagResponse.Constraint(
                                sc.getContextDefinitionName(),
                                sc.getOperator() != null ? sc.getOperator() : Operator.IN.getValue(),
                                FeatureFlagEvaluator.splitValues(sc.getContextValues()),
                                ContextType.fromValue(sc.getContextType()).getValue()));
                        }
                        ClientFlagResponse.Segment seg = new ClientFlagResponse.Segment();
                        seg.setName(null);
                        seg.setConstraints(segConstraints.isEmpty() ? null : segConstraints);
                        segmentList.add(seg);
                    }
                }

                List<FlagConstraintParser.StrategyConstraint> parsed =
                    constraintsByStrategy.getOrDefault(s.getId(), Collections.emptyList());
                for (FlagConstraintParser.StrategyConstraint sc : parsed) {
                    ContextDefinition cd = contextDefMap.getOrDefault(sc.cd(), null);
                    if (cd == null) {
                        failClosed = true;
                        continue;
                    }
                    String fieldName = cd.getContextKey();
                    String ctxType = ContextType.fromValue(cd.getContextType()).getValue();
                    String key = fieldName + "|" + sc.op();
                    constraintsMerged.computeIfAbsent(key, k -> new ConstraintMerge(fieldName, sc.op(), ctxType))
                            .values.add(sc.val());
                }
            }

            List<ClientFlagResponse.Constraint> constraints;
            if (constraintsMerged.isEmpty()) {
                constraints = null;
            } else {
                constraints = new ArrayList<>(constraintsMerged.size());
                for (ConstraintMerge m : constraintsMerged.values()) {
                    constraints.add(new ClientFlagResponse.Constraint(m.fieldName, m.operator, new ArrayList<>(m.values), m.contextType));
                }
            }

            ClientFlagResponse response = new ClientFlagResponse(flag, s, constraints, segmentList);
            if (failClosed) {
                response.setEnabled(false);
                response.setActivation(null);
            }
            return response;
        }).toList();
    }

    public List<ClientEvaluateResponse.ToggleResult> evaluate(Integer projectId, Integer environmentId,
            Map<String, String> context, Long clientInstanceId, List<String> requestedToggles) {
        List<FlagWithStrategy> flags = flagRepository.findByProjectIdWithStrategyForEnvironment(projectId, environmentId);

        Set<String> requestedSet = requestedToggles != null && !requestedToggles.isEmpty()
            ? new HashSet<>(requestedToggles) : null;

        List<Integer> strategyIds = new ArrayList<>();
        List<Integer> segmentIds = new ArrayList<>();
        Set<Integer> contextDefIds = new LinkedHashSet<>();
        Set<Integer> invalidStrategyIds = new HashSet<>();
        Map<Integer, List<FlagConstraintParser.StrategyConstraint>> constraintsByStrategy = new LinkedHashMap<>();
        for (FlagWithStrategy fws : flags) {
            FlagStrategy s = fws.strategy();
            if (s != null) {
                strategyIds.add(s.getId());
                if (s.getSegmentIds() != null) {
                    segmentIds.addAll(s.getSegmentIds());
                }
                if (s.getContextValuesJson() != null && !s.getContextValuesJson().isBlank()) {
                    try {
                        List<FlagConstraintParser.StrategyConstraint> parsed =
                            parseStrategyConstraintsStrict(s.getContextValuesJson());
                        constraintsByStrategy.put(s.getId(), parsed);
                        for (FlagConstraintParser.StrategyConstraint sc : parsed) {
                            contextDefIds.add(sc.cd());
                        }
                    } catch (IllegalArgumentException e) {
                        invalidStrategyIds.add(s.getId());
                    }
                }
            }
        }

        flagStrategyRepository.touchLastUsedAt(strategyIds);

        Map<Integer, List<SegmentContextWithName>> segmentContextsMap;
        if (!segmentIds.isEmpty()) {
            List<SegmentContextWithName> allContexts =
                segmentContextRepository.findContextsBySegmentIdsAndProjectId(segmentIds, projectId);
            segmentContextsMap = new LinkedHashMap<>();
            for (SegmentContextWithName ctx : allContexts) {
                segmentContextsMap.computeIfAbsent(ctx.getSegmentId(), k -> new ArrayList<>()).add(ctx);
            }
        } else {
            segmentContextsMap = Collections.emptyMap();
        }

        Map<Integer, ContextDefinition> contextDefMap =
            contextDefinitionRepository.findByIdsAndProjectId(contextDefIds, projectId);

        List<ClientEvaluateResponse.ToggleResult> results = new ArrayList<>();
        for (FlagWithStrategy fws : flags) {
            if (requestedSet != null && !requestedSet.contains(fws.flag().getKey())) {
                continue;
            }
            FlagStrategy s = fws.strategy();
            if (s != null) {
                if (invalidStrategyIds.contains(s.getId())) {
                    continue;
                }
                boolean unresolved = false;
                if (s.getSegmentIds() != null) {
                    for (Integer segId : s.getSegmentIds()) {
                        if (segmentContextsMap.getOrDefault(segId, Collections.emptyList()).isEmpty()) {
                            unresolved = true;
                            break;
                        }
                    }
                }
                if (!unresolved) {
                    for (FlagConstraintParser.StrategyConstraint sc
                            : constraintsByStrategy.getOrDefault(s.getId(), Collections.emptyList())) {
                        if (!contextDefMap.containsKey(sc.cd())) {
                            unresolved = true;
                            break;
                        }
                    }
                }
                if (unresolved) {
                    continue;
                }
            }
            boolean enabled = evaluator.evaluateFlag(fws.flag(), s, context, segmentContextsMap, contextDefMap);
            asyncMetricRecorder.recordEvaluation(projectId, fws.flag().getId(), environmentId, enabled, clientInstanceId);

            if (enabled) {
                results.add(new ClientEvaluateResponse.ToggleResult(
                    fws.flag().getKey(),
                    true,
                    new ClientEvaluateResponse.VariantData("enabled", true, null)
                ));
            }
        }
        return results;
    }

    @Transactional
    public void recordMetrics(Integer projectId, Integer environmentId, ClientMetricsRequest request, Long clientInstanceId) {
        if (request.getEvaluations() == null) return;
        if (request.getEvaluations().size() > clientProperties.getMaxMetricsBatchSize()) {
            throw new BadRequestException(
                "Metrics batch size exceeds limit: " + clientProperties.getMaxMetricsBatchSize());
        }
        // Validate the entire batch before touching the database so a bad entry
        // cannot leave partially persisted metrics behind.
        Map<String, int[]> validated = new LinkedHashMap<>();
        for (Map.Entry<String, ClientMetricsRequest.EvalCount> entry : request.getEvaluations().entrySet()) {
            ClientMetricsRequest.EvalCount ec = entry.getValue();
            if (ec == null) {
                throw new BadRequestException("Invalid metrics entry for flag '" + entry.getKey() + "'");
            }
            if (ec.getTrueCount() < 0 || ec.getFalseCount() < 0) {
                throw new BadRequestException("Evaluation counts must not be negative for flag '" + entry.getKey() + "'");
            }
            int t = (int) Math.min(ec.getTrueCount(), Integer.MAX_VALUE);
            int f = (int) Math.min(ec.getFalseCount(), Integer.MAX_VALUE);
            validated.put(entry.getKey(), new int[]{t, f});
        }
        Set<String> keys = validated.keySet();
        List<Flag> foundFlags = flagRepository.findByProjectIdAndKeys(projectId, keys);
        Map<String, Flag> flagByKey = new LinkedHashMap<>();
        for (Flag flag : foundFlags) {
            flagByKey.put(flag.getKey(), flag);
        }
        List<PendingMetric> pending = new ArrayList<>();
        for (Map.Entry<String, int[]> entry : validated.entrySet()) {
            Flag flag = flagByKey.get(entry.getKey());
            if (flag != null) {
                pending.add(new PendingMetric(flag.getId(), entry.getValue()[0], entry.getValue()[1]));
            }
        }
        for (PendingMetric pm : pending) {
            flagMetricRepository.recordEvaluations(projectId, pm.flagId(), environmentId, pm.trueCount(), pm.falseCount(), clientInstanceId);
        }
    }

    private record PendingMetric(Integer flagId, int trueCount, int falseCount) {}

    private static class ConstraintMerge {
        final String fieldName;
        final String operator;
        final String contextType;
        final LinkedHashSet<String> values = new LinkedHashSet<>();
        ConstraintMerge(String fieldName, String operator, String contextType) {
            this.fieldName = fieldName;
            this.operator = operator;
            this.contextType = contextType;
        }
    }
}
