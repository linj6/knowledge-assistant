package com.lnjecit.knowledge.assistant.evaluation.runner;

import com.lnjecit.knowledge.assistant.evaluation.metrics.AnswerMetrics;
import com.lnjecit.knowledge.assistant.evaluation.metrics.EvidenceMetrics;
import com.lnjecit.knowledge.assistant.evaluation.metrics.RankingMetrics;
import com.lnjecit.knowledge.assistant.evaluation.model.AnswerEvaluationDataset.Case;
import com.lnjecit.knowledge.assistant.evaluation.model.RetrievalRunData.GoldEvidence;
import com.lnjecit.knowledge.assistant.evaluation.model.RetrievalRunData.SourceSpan;
import com.lnjecit.knowledge.assistant.rag.RagService;
import com.lnjecit.knowledge.assistant.rag.RagService.RagExecutionResult;
import com.lnjecit.knowledge.assistant.rag.context.AssembledContext;
import com.lnjecit.knowledge.assistant.rag.context.SelectedEvidence;
import com.lnjecit.knowledge.assistant.rag.model.RagAnswer;
import com.lnjecit.knowledge.assistant.rag.model.RagError;
import com.lnjecit.knowledge.assistant.rag.model.RagStatus;
import com.lnjecit.knowledge.assistant.rag.trace.RagTrace;
import com.lnjecit.knowledge.assistant.rag.validation.CitationValidator;
import com.lnjecit.knowledge.assistant.rag.validation.StructuredOutputParser;
import com.lnjecit.knowledge.assistant.retrieval.fusion.RrfFusionService;
import com.lnjecit.knowledge.assistant.retrieval.keyword.KeywordChunkMapper;
import com.lnjecit.knowledge.assistant.retrieval.model.RankedChunk;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics.Candidate;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalDiagnostics.Phase;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalParameters;
import com.lnjecit.knowledge.assistant.retrieval.model.RetrievalStrategy;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedDocument;
import com.lnjecit.knowledge.assistant.retrieval.snapshot.PublishedVersionSnapshot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** P3 独立入口，复用生产 Trace 和 M4 评分协议。 */
public final class P3BaselineRunner {
    private P3BaselineRunner() {}

    public record Span(String path, String sourceSha256, long sourceStart, long sourceEnd, String quote) {}

    public record Question(String questionId, String query, String reviewStatus, List<Span> evidence) {}

    public record Dataset(String knowledgeBaseId, String snapshotHash, List<Question> questions) {}

    public static Dataset load(Path file) throws IOException {
        return LiveEvaluationRunner.JSON.readValue(Files.readString(file), Dataset.class);
    }

    public static Map<Long, RankedChunk> resolveCandidates(
            RagTrace trace, PublishedVersionSnapshot snapshot, KeywordChunkMapper chunks) {
        if (!snapshot.snapshotHash().equals(trace.retrieval().diagnostics().snapshotHash()))
            throw new IllegalArgumentException("P3_SNAPSHOT_MISMATCH");
        List<Long> ids = trace.retrieval().diagnostics().stages().stream()
                .flatMap(stage -> stage.candidates().stream())
                .map(Candidate::chunkId)
                .distinct()
                .toList();
        if (ids.isEmpty()) return Map.of();
        Map<Long, RankedChunk> resolved = new LinkedHashMap<>();
        for (KeywordChunkMapper.Row row : chunks.find(ids)) {
            if (!snapshot.knowledgeBaseId().equals(row.knowledgeBaseId())
                    || !snapshot.knowledgeBaseId().equals(row.documentKnowledgeBaseId())
                    || !row.documentId().equals(row.versionDocumentId())
                    || !row.indexVersionId().equals(row.activeVersionId())
                    || !snapshot.documents().contains(new PublishedDocument(row.documentId(), row.indexVersionId())))
                throw new IllegalStateException("P3_CANDIDATE_SNAPSHOT_MISMATCH");
            resolved.put(
                    row.chunkId(),
                    new RankedChunk(
                            row.chunkId(),
                            row.documentId(),
                            row.indexVersionId(),
                            row.knowledgeBaseId(),
                            row.content(),
                            row.sourceStart(),
                            row.sourceEnd(),
                            row.headingPath(),
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null));
        }
        if (resolved.size() != ids.size() || !resolved.keySet().containsAll(ids))
            throw new IllegalStateException("P3_MISSING_SOURCE_CHUNK");
        return Map.copyOf(resolved);
    }

    public static RagExecutionResult capture(
            RagService rag, long knowledgeBaseId, String query, String snapshotHash, boolean authorizeModels) {
        if (!authorizeModels) throw new IllegalArgumentException("P3_MODEL_AUTHORIZATION_REQUIRED");
        if (snapshotHash == null || snapshotHash.isBlank()) throw new IllegalArgumentException("P3_SNAPSHOT_REQUIRED");
        // 单轮入口使用原始问题以及空 History 和 Memory；生成前检查发布快照。
        return rag.executeWithTrace(
                knowledgeBaseId,
                query,
                RetrievalStrategy.HYBRID_RRF,
                RetrievalParameters.defaults(),
                result -> {
                    if (!snapshotHash.equals(result.diagnostics().snapshotHash()))
                        throw new IllegalStateException("P3_SNAPSHOT_MISMATCH");
                },
                RagTrace.Mode.DETAILED);
    }

    public static void archive(
            Path file,
            String questionId,
            RagExecutionResult run,
            Map<Long, RankedChunk> sourceChunks,
            JsonNode effectiveConfiguration,
            JsonNode modelAccounting)
            throws IOException {
        ObjectNode archive = LiveEvaluationRunner.JSON.createObjectNode();
        archive.put("questionId", questionId);
        archive.set("execution", LiveEvaluationRunner.JSON.valueToTree(run));
        archive.set("sourceChunks", LiveEvaluationRunner.JSON.valueToTree(sourceChunks));
        archive.set("effectiveConfiguration", effectiveConfiguration);
        archive.set("modelAccounting", modelAccounting);
        Files.writeString(file, LiveEvaluationRunner.JSON.writeValueAsString(archive), StandardOpenOption.CREATE_NEW);
    }

    public static List<RankedChunk> replay(
            RagTrace trace, Map<Long, RankedChunk> sourceChunks, RetrievalParameters requested) {
        return replay(trace, sourceChunks, RetrievalStrategy.HYBRID_RRF, requested);
    }

    static List<RankedChunk> replay(
            RagTrace trace,
            Map<Long, RankedChunk> sourceChunks,
            RetrievalStrategy strategy,
            RetrievalParameters requested) {
        requested.validate(strategy);
        RetrievalParameters recorded = trace.retrieval().parameters();
        if (requested.vectorTopK() > recorded.vectorTopK() || requested.bm25TopK() > recorded.bm25TopK())
            throw new IllegalArgumentException("P3_REPLAY_DEPTH_EXCEEDS_CAPTURE");
        List<RankedChunk> vector = channel(trace, Phase.VECTOR, requested.vectorTopK(), sourceChunks);
        List<RankedChunk> bm25 = channel(trace, Phase.BM25, requested.bm25TopK(), sourceChunks);
        List<RankedChunk> ranked =
                switch (strategy) {
                    case VECTOR -> vector;
                    case BM25 -> bm25;
                    case HYBRID_RRF -> new RrfFusionService().fuse(vector, bm25, requested);
                    default -> throw new IllegalArgumentException("P3_UNSUPPORTED_REPLAY_STRATEGY");
                };
        return finalPrefix(ranked, requested.finalTopK());
    }

    static List<RankedChunk> fusedPool(RagTrace trace, Map<Long, RankedChunk> chunks) {
        RetrievalParameters parameters = RetrievalParameters.defaults();
        return new RrfFusionService()
                .fuse(
                        channel(trace, Phase.VECTOR, parameters.vectorTopK(), chunks),
                        channel(trace, Phase.BM25, parameters.bm25TopK(), chunks),
                        parameters);
    }

    static List<RankedChunk> finalPrefix(List<RankedChunk> ranked, int topK) {
        List<RankedChunk> result = new java.util.ArrayList<>();
        for (RankedChunk chunk : ranked.subList(0, Math.min(topK, ranked.size())))
            result.add(new RankedChunk(
                    chunk.chunkId(),
                    chunk.documentId(),
                    chunk.indexVersionId(),
                    chunk.knowledgeBaseId(),
                    chunk.content(),
                    chunk.sourceStart(),
                    chunk.sourceEnd(),
                    chunk.headingPath(),
                    chunk.vectorRank(),
                    chunk.vectorDistance(),
                    chunk.bm25Rank(),
                    chunk.bm25Score(),
                    chunk.rrfScore(),
                    chunk.rerankScore(),
                    result.size() + 1));
        return List.copyOf(result);
    }

    private static List<RankedChunk> channel(
            RagTrace trace, Phase phase, int limit, Map<Long, RankedChunk> sourceChunks) {
        List<Candidate> candidates = trace.retrieval().diagnostics().stages().stream()
                .filter(stage -> stage.phase() == phase)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("P3_MISSING_CHANNEL"))
                .candidates();
        return candidates.stream()
                .limit(limit)
                .map(candidate -> {
                    RankedChunk chunk = sourceChunks.get(candidate.chunkId());
                    if (chunk == null || !candidate.chunkId().equals(chunk.chunkId()))
                        throw new IllegalArgumentException("P3_MISSING_SOURCE_CHUNK");
                    boolean vector = phase == Phase.VECTOR;
                    return new RankedChunk(
                            chunk.chunkId(),
                            chunk.documentId(),
                            chunk.indexVersionId(),
                            chunk.knowledgeBaseId(),
                            chunk.content(),
                            chunk.sourceStart(),
                            chunk.sourceEnd(),
                            chunk.headingPath(),
                            vector ? candidate.rank() : null,
                            vector ? candidate.score() : null,
                            vector ? null : candidate.rank(),
                            vector ? null : candidate.score(),
                            null,
                            null,
                            null);
                })
                .toList();
    }

    public record Scores(
            EvidenceMetrics.Result finalEvidence,
            EvidenceMetrics.Result contextEvidence,
            RankingMetrics.Result ranking,
            EvidenceMetrics.Result firstContextEvidence,
            EvidenceMetrics.Result fallbackContextEvidence) {}

    public static Scores score(
            RagExecutionResult run,
            EvidenceMetrics.Gold gold,
            List<EvidenceMetrics.Source> sources,
            RankingMetrics.Fixture labeledPool,
            RankingMetrics.Run rankingRun,
            int k) {
        String status = run.retrieval() == null
                ? "MISSING"
                : run.retrieval().diagnostics().status().name().equals("FAILED") ? "FAILED" : "SUCCESS";
        EvidenceMetrics.Run finalRun = new EvidenceMetrics.Run(
                status,
                run.retrieval() == null
                        ? List.of()
                        : run.retrieval().chunks().stream()
                                .map(c -> new EvidenceMetrics.Candidate(
                                        c.documentId(),
                                        c.indexVersionId(),
                                        c.finalRank(),
                                        c.sourceStart(),
                                        c.sourceEnd()))
                                .toList());
        AssembledContext first = run.firstContext() == null ? run.context() : run.firstContext();
        AssembledContext retry = run.retryContext();
        AssembledContext delivered = run.context();
        if (run.trace() != null) {
            List<RagTrace.ModelCall> calls = run.trace().modelCalls();
            RagTrace.Fallback fallback = run.trace().fallback();
            int split = fallback == null ? calls.size() : fallback.modelCallStartIndex();
            if (!hasGeneration(calls.subList(0, split))) first = null;
            if (!hasGeneration(calls.subList(split, calls.size()))) retry = null;
            delivered = run.answer() == null
                    ? null
                    : fallback != null && Integer.valueOf(2).equals(fallback.deliveredRound()) ? retry : first;
        }
        return new Scores(
                EvidenceMetrics.calculate(gold, finalRun, sources, k),
                scoreContext(delivered, gold, sources),
                labeledPool == null ? null : RankingMetrics.calculate(labeledPool, rankingRun, k),
                scoreContext(first, gold, sources),
                scoreContext(retry, gold, sources));
    }

    private static boolean hasGeneration(List<RagTrace.ModelCall> calls) {
        return calls.stream().anyMatch(call -> call.phase() == RagTrace.Phase.GENERATION);
    }

    private static EvidenceMetrics.Result scoreContext(
            AssembledContext context, EvidenceMetrics.Gold gold, List<EvidenceMetrics.Source> sources) {
        // Context 评分使用实际注入的来源区间，按注入顺序重新编号。
        EvidenceMetrics.Run contextRun = null;
        if (context != null) {
            List<EvidenceMetrics.Candidate> selected = new java.util.ArrayList<>();
            for (SelectedEvidence evidence : context.selectedEvidence())
                selected.add(new EvidenceMetrics.Candidate(
                        evidence.documentId(),
                        evidence.indexVersionId(),
                        selected.size() + 1,
                        evidence.sourceStart(),
                        evidence.sourceEnd()));
            contextRun = new EvidenceMetrics.Run("SUCCESS", selected);
        }
        return contextRun == null
                ? null
                : EvidenceMetrics.calculate(
                        gold,
                        contextRun,
                        sources,
                        Math.max(1, contextRun.chunks().size()));
    }

    public record QuestionScores(
            List<Scores> spans,
            Double finalRecall,
            Integer finalCec,
            Double contextRecall,
            Integer contextCec,
            Double firstContextRecall,
            Double fallbackContextRecall,
            RagAnswer deliveredAnswer,
            RagTrace.Fallback fallback,
            Boolean citationValid,
            int extraModelCalls) {}

    public record FallbackSummary(
            boolean enabled,
            int triggered,
            int succeeded,
            int skipped,
            int failed,
            int cancelled,
            long extraModelCalls,
            long elapsedMillis,
            long knownExtraTokens,
            int unknownUsageQuestions) {}

    public static FallbackSummary summarizeFallback(boolean enabled, List<QuestionScores> scores) {
        int triggered = 0;
        int succeeded = 0;
        int skipped = 0;
        int failed = 0;
        int cancelled = 0;
        long calls = 0;
        long elapsed = 0;
        long tokens = 0;
        int unknown = 0;
        for (QuestionScores question : scores) {
            RagTrace.Fallback fallback = question.fallback();
            if (fallback == null) continue;
            if (!enabled) throw new IllegalArgumentException("P3_FALLBACK_GROUP_MISMATCH");
            calls += question.extraModelCalls();
            if (fallback.elapsedMillis() != null) elapsed += fallback.elapsedMillis();
            if (question.extraModelCalls() > 0) {
                if (fallback.extraUsage() == null || fallback.extraUsage().totalTokens() == null) unknown++;
                else tokens += fallback.extraUsage().totalTokens();
            }
            String reason = fallback.reason();
            if (!"STRATEGY_INELIGIBLE".equals(reason)
                    && !"FIRST_ROUND_INELIGIBLE".equals(reason)
                    && !"FIRST_GENERATION_NOT_EXECUTED".equals(reason)) triggered++;
            if ("CANCELLED".equals(reason)) cancelled++;
            else if (Integer.valueOf(2).equals(fallback.deliveredRound())) succeeded++;
            else if (fallback.second() != null || "FAILED".equals(reason)) failed++;
            else skipped++;
        }
        return new FallbackSummary(
                enabled, triggered, succeeded, skipped, failed, cancelled, calls, elapsed, tokens, unknown);
    }

    private static Boolean citationValid(RagExecutionResult run) {
        RagAnswer answer = run.answer();
        if (answer == null) return null;
        if (answer.error() == RagError.CITATION_INVALID) return false;
        if (answer.status() != RagStatus.ANSWERED) return null;
        if (run.context() == null || run.context().selectedEvidence().isEmpty() || run.retrieval() == null)
            return false;
        try {
            return new CitationValidator()
                    .validate(
                            new StructuredOutputParser.ParsedOutput(
                                    true,
                                    answer.answer(),
                                    answer.citations().stream()
                                            .map(citation -> citation.evidenceId())
                                            .toList()),
                            run.context().selectedEvidence().getFirst().knowledgeBaseId(),
                            run.context(),
                            run.retrieval().diagnostics().status(),
                            run.citationScope())
                    .equals(answer.citations());
        } catch (CitationValidator.InvalidCitationException invalid) {
            return false;
        }
    }

    public static QuestionScores scoreQuestion(
            RagExecutionResult run, Question question, List<EvidenceMetrics.Source> sources, int k) {
        // M4 Gold 的来源是单文档，逐区间复用同一覆盖判定，再汇总整题的分母。
        List<Scores> spans = question.evidence().stream()
                .map(span -> score(
                        run,
                        new EvidenceMetrics.Gold(
                                true,
                                "FROZEN".equals(question.reviewStatus()) ? "CONFIRMED" : "PENDING",
                                "ALL",
                                span.path(),
                                span.sourceSha256(),
                                List.of(new GoldEvidence(
                                        "required", new SourceSpan(span.sourceStart(), span.sourceEnd())))),
                        sources,
                        null,
                        null,
                        k))
                .toList();
        Double finalRecall = recall(spans.stream().map(Scores::finalEvidence).toList());
        Double contextRecall =
                recall(spans.stream().map(Scores::contextEvidence).toList());
        RagTrace.Fallback fallback = run.trace() == null ? null : run.trace().fallback();
        return new QuestionScores(
                spans,
                finalRecall,
                finalRecall == null ? null : finalRecall == 1 ? 1 : 0,
                contextRecall,
                contextRecall == null ? null : contextRecall == 1 ? 1 : 0,
                recall(spans.stream().map(Scores::firstContextEvidence).toList()),
                recall(spans.stream().map(Scores::fallbackContextEvidence).toList()),
                run.answer(),
                fallback,
                citationValid(run),
                fallback == null ? 0 : run.trace().modelCalls().size() - fallback.modelCallStartIndex());
    }

    private static Double recall(List<EvidenceMetrics.Result> spans) {
        if (spans.isEmpty() || spans.stream().anyMatch(result -> result == null || result.evidenceCount() == 0))
            return null;
        return spans.stream().mapToInt(EvidenceMetrics.Result::covered).sum() / (double) spans.size();
    }

    public static AnswerMetrics.Result scoreAnswer(
            AnswerMetrics.DatasetInput dataset, Case gold, AnswerMetrics.Review humanReview) {
        return AnswerMetrics.calculate(dataset, gold, humanReview);
    }
}
