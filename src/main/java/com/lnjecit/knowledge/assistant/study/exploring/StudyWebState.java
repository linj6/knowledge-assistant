package com.lnjecit.knowledge.assistant.study.exploring;

import com.lnjecit.knowledge.assistant.infrastructure.ai.ModelCallCancellation;
import com.lnjecit.knowledge.assistant.study.exploring.StudyExplorer.ExplorationException;
import com.lnjecit.knowledge.assistant.study.model.StudySourceMode;
import com.lnjecit.knowledge.assistant.study.web.PublicWebUrl;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService.Candidate;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 单个任务串行使用，候选权限在完整批次提交时生效。 */
public final class StudyWebState {
    public record Limits(int searches, int fetches, int candidates, int snapshotCodePoints) {
        public Limits {
            if (searches < 0 || fetches < 0 || candidates < 0 || snapshotCodePoints <= 0) {
                throw new IllegalArgumentException("INVALID_WEB_LIMITS");
            }
        }

        public static Limits defaults() {
            return new Limits(2, 4, 20, 3000);
        }
    }

    private final StudySourceMode source;
    private final Map<String, String> queries;
    private final Set<String> snapshotQueries = new LinkedHashSet<>();
    private final Set<String> selected = new HashSet<>();
    private final Limits limits;
    private final Runnable deadlineCheckpoint;
    private final Map<String, Candidate> authorized = new LinkedHashMap<>();
    private final Map<String, Candidate> pending = new LinkedHashMap<>();
    private final Set<String> attemptedFetches = new HashSet<>();
    private final Set<String> failedPages = new HashSet<>();
    private final Map<String, String> fetched = new HashMap<>();
    private Runnable loopCheckpoint = () -> {};
    private Runnable dispatchCheckpoint = () -> {};
    private int searchDispatches;
    private int fetchDispatches;

    public StudyWebState() {
        this(Limits.defaults(), () -> {});
    }

    public StudyWebState(Limits limits, Runnable deadlineCheckpoint) {
        this(StudySourceMode.WEB, Map.of(), limits, deadlineCheckpoint);
    }

    public static StudyWebState forTask(StudySourceMode source, List<String> externalQueries) {
        Map<String, String> queries = new LinkedHashMap<>();
        if (source == StudySourceMode.HYBRID) {
            if (externalQueries.isEmpty() || externalQueries.size() > 6) {
                throw new IllegalArgumentException("INVALID_EXTERNAL_QUERY_COUNT");
            }
            for (String query : externalQueries) queries.put(UUID.randomUUID().toString(), query);
        }
        return new StudyWebState(source, queries, Limits.defaults(), () -> {});
    }

    private StudyWebState(
            StudySourceMode source, Map<String, String> queries, Limits limits, Runnable deadlineCheckpoint) {
        this.source = Objects.requireNonNull(source);
        this.queries = Collections.unmodifiableMap(new LinkedHashMap<>(queries));
        this.limits = Objects.requireNonNull(limits);
        this.deadlineCheckpoint = Objects.requireNonNull(deadlineCheckpoint);
    }

    public StudySourceMode source() {
        return source;
    }

    Map<String, String> authorizedQueries() {
        return queries;
    }

    public String authorizedQuery(String id) {
        return source == StudySourceMode.HYBRID ? queries.get(id) : null;
    }

    public boolean selected(String id) {
        return selected.contains(id);
    }

    public void recordSelection(String id) {
        selected.add(id);
    }

    void bindLoop(Runnable checkpoint, Runnable beforeDispatch) {
        loopCheckpoint = checkpoint;
        dispatchCheckpoint = beforeDispatch;
    }

    void unbindLoop() {
        bindLoop(() -> {}, () -> {});
    }

    int authorizedCount() {
        return authorized.size();
    }

    public void checkpoint() {
        ModelCallCancellation.checkpoint();
        if (Thread.currentThread().isInterrupted()) {
            throw new ExplorationException("EXPLORATION_INTERRUPTED");
        }
        deadlineCheckpoint.run();
        loopCheckpoint.run();
    }

    public List<Candidate> stage(List<Candidate> results) {
        Map<String, Candidate> items = new LinkedHashMap<>();
        long newCandidates = pending.keySet().stream()
                .filter(url -> !authorized.containsKey(url))
                .count();
        for (Candidate result : results) {
            String url = result.url();
            if (!PublicWebUrl.accepts(url)) continue;
            Candidate previous = pending.getOrDefault(url, authorized.get(url));
            if (previous == null && authorized.size() + newCandidates >= limits.candidates()) continue;
            if (previous == null) newCandidates++;
            String title = previous != null && previous.title() != null ? previous.title() : result.title();
            Candidate item = new Candidate(title == null || title.isBlank() ? null : title, url, result.snippet());
            pending.put(url, item);
            items.put(url, item);
        }
        return List.copyOf(items.values());
    }

    /** 调用方提交预算裁剪后实际交付的搜索条目，失败批次直接丢弃暂存。 */
    public void commitBatch(List<Candidate> delivered) {
        checkpoint();
        for (Candidate candidate : delivered) {
            if (pending.containsKey(candidate.url())) {
                authorized.merge(
                        candidate.url(),
                        candidate,
                        (previous, current) -> previous.title() != null ? previous : current);
            }
        }
        discardBatch();
    }

    public void discardBatch() {
        pending.clear();
    }

    public Candidate authorized(String url) {
        return authorized.get(url);
    }

    public boolean failedPage(String url) {
        return failedPages.contains(url);
    }

    public void markFailedPage(String url) {
        failedPages.add(url);
    }

    public String fetchedEvidenceId(String url) {
        return fetched.get(url);
    }

    public void recordFetched(String url, String id) {
        fetched.put(url, id);
    }

    public void recordSnapshotQuery(String query) {
        snapshotQueries.add(query);
    }

    public List<String> snapshotQueries() {
        return List.copyOf(snapshotQueries);
    }

    public int snapshotCodePoints() {
        return limits.snapshotCodePoints();
    }

    public int searchDispatches() {
        return searchDispatches;
    }

    public int fetchDispatches() {
        return fetchDispatches;
    }

    public boolean tryDispatchSearch() {
        checkpoint();
        if (searchDispatches >= limits.searches()) return false;
        dispatchCheckpoint.run();
        searchDispatches++;
        return true;
    }

    boolean canFetchUntriedCandidate() {
        return fetchDispatches < limits.fetches()
                && authorized.keySet().stream().anyMatch(url -> !attemptedFetches.contains(url));
    }

    public boolean tryDispatchFetch(String url) {
        checkpoint();
        if (fetchDispatches >= limits.fetches()) return false;
        dispatchCheckpoint.run();
        fetchDispatches++;
        attemptedFetches.add(url);
        return true;
    }
}
