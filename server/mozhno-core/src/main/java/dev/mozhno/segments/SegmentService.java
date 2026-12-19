package dev.mozhno.segments;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.cache.annotation.CacheEvict;
import dev.mozhno.events.DomainEvent;
import dev.mozhno.events.DomainEventPublisher;
import dev.mozhno.spi.QuotaSpi;
import dev.mozhno.CacheNames;
import dev.mozhno.Operator;
import dev.mozhno.exception.BadRequestException;
import dev.mozhno.exception.NotFoundException;
import dev.mozhno.contexts.ContextService;
import dev.mozhno.util.QuotaValidator;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
/**
 * Service for managing user segments, including their context-based targeting rules.
 * Enforces quota limits on segment creation.
 */
@Service
public class SegmentService {
    private final SegmentRepository segmentRepository;
    private final SegmentContextRepository segmentContextRepository;
    private final DomainEventPublisher events;
    private final QuotaSpi quotaSpi;
    private final ContextService contextService;

    public SegmentService(SegmentRepository segmentRepository, SegmentContextRepository segmentContextRepository,
                          DomainEventPublisher events, QuotaSpi quotaSpi, ContextService contextService) {
        this.segmentRepository = segmentRepository;
        this.segmentContextRepository = segmentContextRepository;
        this.events = events;
        this.quotaSpi = quotaSpi;
        this.contextService = contextService;
    }

    /**
     * Returns all segments belonging to a project.
     *
     * @param projectId the project ID
     * @return list of segment responses with their context rules
     */
    @Transactional(readOnly = true)
    public List<Segment> findByProjectId(Integer projectId) {
        return segmentRepository.findByProjectId(projectId);
    }

    @Transactional(readOnly = true)
    public Segment findById(Integer id, Integer projectId) {
        Segment segment;
        if (projectId != null) {
            segment = segmentRepository.findByIdAndProjectId(id, projectId);
        } else {
            segment = segmentRepository.findById(id);
        }
        if (segment == null) throw new NotFoundException("Segment", id);
        return segment;
    }

    @Transactional
    @CacheEvict(value = CacheNames.CLIENT_FLAGS, allEntries = true)
    public Segment create(SegmentRequest request) {
        QuotaValidator.check(quotaSpi.canCreateSegment(request.getProjectId()));

        validateContextValues(request, request.getProjectId());

        Segment segment = new Segment();
        segment.setProjectId(request.getProjectId());
        segment.setName(request.getName());
        segment.setDescription(request.getDescription());
        if (request.getIcon() != null) segment.setIcon(request.getIcon());
        if (request.getColor() != null) segment.setColor(request.getColor());
        Segment saved = segmentRepository.save(segment);

        if (request.getContext() != null && !request.getContext().isEmpty()) {
            segmentContextRepository.saveBatch(saved.getId(), request.getContext());
        }

        events.publish(DomainEvent.of(saved.getProjectId(), "segment.created", "segment",
            saved.getId(), saved.getName(), "Segment created"));
        return saved;
    }

    @Transactional
    @CacheEvict(value = CacheNames.CLIENT_FLAGS, allEntries = true)
    public Segment update(Integer id, SegmentRequest request) {
        Segment segment;
        if (request.getProjectId() != null) {
            segment = segmentRepository.findByIdAndProjectId(id, request.getProjectId());
        } else {
            segment = segmentRepository.findById(id);
        }
        if (segment == null) throw new NotFoundException("Segment", id);
        segment.setName(request.getName());
        segment.setDescription(request.getDescription());
        if (request.getIcon() != null) segment.setIcon(request.getIcon());
        if (request.getColor() != null) segment.setColor(request.getColor());

        validateContextValues(request, segment.getProjectId());

        Segment saved = segmentRepository.save(segment);

        segmentContextRepository.deleteBySegmentId(id);
        if (request.getContext() != null && !request.getContext().isEmpty()) {
            segmentContextRepository.saveBatch(id, request.getContext());
        }

        events.publish(DomainEvent.of(saved.getProjectId(), "segment.updated", "segment",
            saved.getId(), saved.getName(), "Segment updated"));
        return saved;
    }

    @Transactional
    @CacheEvict(value = CacheNames.CLIENT_FLAGS, allEntries = true)
    public void delete(Integer id, Integer projectId) {
        Segment segment;
        if (projectId != null) {
            segment = segmentRepository.findByIdAndProjectId(id, projectId);
        } else {
            segment = segmentRepository.findById(id);
        }
        if (segment == null) throw new NotFoundException("Segment", id);
        int usage = segmentRepository.countFlagsBySegmentIds(java.util.List.of(id)).getOrDefault(id, 0);
        if (usage > 0) {
            throw new BadRequestException(
                "Cannot delete segment: it is used by " + usage + " flag(s)");
        }
        segmentContextRepository.deleteBySegmentId(id);
        int deleted = segmentRepository.deleteById(id, projectId);
        if (deleted == 0) throw new NotFoundException("Segment", id);
        events.publish(DomainEvent.of(projectId, "segment.deleted", "segment",
            id, segment.getName(), "Segment deleted"));
    }

    public List<SegmentContext> getContexts(Integer segmentId) {
        return segmentContextRepository.findBySegmentId(segmentId);
    }

    public List<SegmentContextRepository.SegmentContextWithName> getContextsForSegments(List<Integer> segmentIds) {
        return segmentContextRepository.findContextsBySegmentIds(segmentIds);
    }

    @Transactional(readOnly = true)
    public Map<Integer, Integer> countFlagsBySegments(List<Integer> segmentIds) {
        return segmentRepository.countFlagsBySegmentIds(segmentIds);
    }

    private void validateContextValues(SegmentRequest request, Integer projectId) {
        if (request.getContext() == null || request.getContext().isEmpty()) {
            throw new BadRequestException("At least one targeting condition is required");
        }

        List<SegmentRequest.ContextEntry> entries = request.getContext();
        java.util.Set<Integer> contextDefIds = new java.util.LinkedHashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            SegmentRequest.ContextEntry entry = entries.get(i);
            String label = "Constraint #" + (i + 1);
            if (entry.getContextDefinitionId() == null) {
                throw new BadRequestException(label + ": contextDefinitionId is required");
            }
            String operator = entry.getOperator();
            if (operator == null || operator.isBlank()) {
                throw new BadRequestException(label + ": operator is required");
            }
            if (Operator.fromValue(operator) == null) {
                throw new BadRequestException(label + ": unknown operator '" + operator + "'");
            }
            String values = entry.getContextValues();
            if (values == null || values.isBlank()) {
                throw new BadRequestException(label + ": values are required");
            }
            contextDefIds.add(entry.getContextDefinitionId());
            if (Operator.isMulti(operator)) continue;
            long nonEmptyCount = Arrays.stream(values.split(","))
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .count();
            if (nonEmptyCount > 1) {
                throw new BadRequestException(
                    label + ": single-value operator '" + operator +
                    "' cannot have multiple values (got " + nonEmptyCount + ")");
            }
        }

        contextService.validateDefinitionsInProject(contextDefIds, projectId);

        Map<Integer, String> valuesByDefId = new HashMap<>();
        for (SegmentRequest.ContextEntry entry : request.getContext()) {
            if (entry.getContextValues() != null && !entry.getContextValues().isBlank()) {
                valuesByDefId.merge(entry.getContextDefinitionId(), entry.getContextValues(),
                    (a, b) -> a + ", " + b);
            }
        }
        contextService.validateStrictValues(valuesByDefId, projectId);
    }
}