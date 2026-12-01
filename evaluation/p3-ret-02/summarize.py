"""Aggregate the frozen RET-02 replay without requiring any model access."""

import json
from collections import Counter, defaultdict
from pathlib import Path
from statistics import mean

output = Path("evaluation/p3-ret-02")
data = json.loads(Path("target/evaluation/p3-ret-02/replay.json").read_bytes())
ret01 = json.loads(Path("evaluation/p3-ret-01/results.json").read_bytes())
baseline = json.loads(Path("evaluation/p3-baseline-01b/results.json").read_bytes())
assert data["snapshotHash"] == ret01["snapshotHash"] == baseline["snapshotHash"]
assert data["goldSha256"] == ret01["goldSha256"] == baseline["goldSha256"]
old = {}
reviews = defaultdict(list)
for config in ret01["configurations"]:
    for row in config["questions"]:
        key = (config["strategy"], config["parameters"]["rrfK"],
               config["parameters"]["finalTopK"], row["questionId"])
        old[key] = row
        reviews[row["questionId"]].append(row)

data["ret01Commit"] = "f971ae8"
data["semanticReview"] = "PENDING_INDEPENDENT_HUMAN_REVIEW"
data["prompt"] = {"version": "rag-answer-v1", "requestBudget": 12000, "outputReserve": 1024}
data["rerankAccounting"] = {
    "model": "qwen3-rerank",
    "region": "DashScope Beijing",
    "cnyPerMillionInputTokens": 0.50,
    "attempts": len(list(Path("target/evaluation/p3-ret-02").glob("*.attempt"))),
    "successfulCalls": len(data["rerankCalls"]),
    "embeddingCalls": 0,
    "chatCalls": 0,
    "providerUsageAvailable": False,
}
calls = data["rerankCalls"]
accounting = data["rerankAccounting"]
accounting["estimatedSuccessfulInputTokens"] = sum(c["estimatedInputTokens"] for c in calls)
accounting["estimatedCny"] = accounting["estimatedSuccessfulInputTokens"] * 0.50 / 1_000_000
accounting["elapsedMs"] = sum(c["elapsedMs"] for c in calls)

# 逐事实审阅冻结原文后记录充分区间组合。空组合表示需要另审正文。
fact_spans = {
    "01": [(1,), (2,), (3,)],
    "02": [(2,), (1, 3), (5,), (4, 6)],
    "03": [(1,), (2,), (3,), (4,)],
    "04": [(1, 2)],
    "05": [(2,), (1,), ()],
    "06": [(1,), (1,), (1,), (1,), (1,)],
    "07": [(1,), (1,)],
    "08": [(1,), (1, 2), (1,)],
    "09": [(1, 2), (2, 3), (2,)],
    "10": [(3, 4), (), (3, 4)],
}
groups = defaultdict(list)
for row in data["rows"]:
    strategy = row["strategy"]
    k = row["finalTopK"]
    budget = row["evidenceBudget"]
    question = row["questionId"]
    selected = set(row["contextIds"])
    assert len(row["finalIds"]) == len(set(row["finalIds"])) == k
    assert row["contextIds"] == [chunk for chunk in row["finalIds"] if chunk in selected]
    assert row["budgetExcluded"] + len(selected) == k
    assert row["evidenceEstimatedTokens"] <= budget
    assert row["evidenceCharacters"] <= row["maxCharacters"]
    if row["requestFits"]:
        assert row["requestEstimatedTokensWithOutput"] <= data["prompt"]["requestBudget"]
    if budget == 4000 and strategy != "HYBRID_RERANK":
        previous = old[strategy, 60, k, question]
        for field in ("finalIds", "contextIds", "evidenceEstimatedTokens", "budgetExcluded", "gold"):
            assert row[field] == previous[field], (field, strategy, k, question)
    base = old["HYBRID_RRF", 60, 5, question]
    row["changesFromOriginal"] = {
        "contextAdded": [chunk for chunk in row["contextIds"] if chunk not in base["contextIds"]],
        "contextRemoved": [chunk for chunk in base["contextIds"] if chunk not in selected],
        "contextRecallDelta": row["gold"]["contextRecall"] - base["gold"]["contextRecall"],
    }
    exact = [prior for prior in reviews[question] if set(prior["contextIds"]) == selected]
    subsets = [prior for prior in reviews[question] if set(prior["contextIds"]) < selected]
    covered = {i for i, span in enumerate(row["gold"]["spans"], 1) if span["contextEvidence"]["covered"]}
    facts = []
    for index, fact in enumerate(base["semanticDraft"]["facts"]):
        exact_labels = {prior["semanticDraft"]["facts"][index]["status"] for prior in exact}
        subset_labels = {prior["semanticDraft"]["facts"][index]["status"] for prior in subsets}
        required = fact_spans[question[-2:]][index]
        if required and set(required) <= covered:
            status, basis = "COMPLETE", "REVIEWED_GOLD_SPANS_IN_CONTEXT"
        elif len(exact_labels) == 1:
            status = exact_labels.pop()
            basis = "SAME_RET01_EVIDENCE_SET"
        elif not exact and "COMPLETE" in subset_labels:
            status, basis = "COMPLETE", "INCLUDES_COMPLETE_RET01_EVIDENCE_SET"
        else:
            status, basis = "UNREVIEWED", "REQUIRES_REVIEW_OF_CHANGED_EVIDENCE"
        fact_result = {"fact": fact["fact"], "status": status, "basis": basis}
        if basis == "REVIEWED_GOLD_SPANS_IN_CONTEXT":
            fact_result["goldIntervalIds"] = [base["goldIntervals"][i - 1] for i in required]
        facts.append(fact_result)
    row["semanticDraft"] = {"status": data["semanticReview"], "facts": facts}
    groups[strategy, k, budget].append(row)

table = [
    "| 策略 | Final K | Evidence 预算 | 题数 | Final Recall | Final CEC | Context Recall | Context CEC | Final/Evidence 数 | Evidence 估算 Token | 排除 | 完整请求可行 | 语义草案 完整/部分/缺失/待审 |",
    "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
]
data["summaries"] = []
for (strategy, k, budget), rows in sorted(groups.items()):
    count = len(rows)
    summary = {
        "strategy": strategy, "finalTopK": k, "evidenceBudget": budget, "questions": count,
        "finalRecall": mean(r["gold"]["finalRecall"] for r in rows),
        "finalCec": sum(r["gold"]["finalCec"] for r in rows),
        "contextRecall": mean(r["gold"]["contextRecall"] for r in rows),
        "contextCec": sum(r["gold"]["contextCec"] for r in rows),
        "contextCount": sum(len(r["contextIds"]) for r in rows),
        "evidenceEstimatedTokens": sum(r["evidenceEstimatedTokens"] for r in rows),
        "budgetExcluded": sum(r["budgetExcluded"] for r in rows),
        "requestFits": sum(r["requestFits"] for r in rows),
        "characterLimitChangedSelection": sum(r["characterLimitChangedSelection"] for r in rows),
    }
    labels = Counter(f["status"] for r in rows for f in r["semanticDraft"]["facts"])
    summary["semanticDraftCounts"] = dict(labels)
    data["summaries"].append(summary)
    semantic = "/".join(str(labels[s]) for s in ("COMPLETE", "PARTIAL", "MISSING", "UNREVIEWED"))
    table.append(
        f"| {strategy} | {k} | {budget} | {count} | {summary['finalRecall']:.2%} | "
        f"{summary['finalCec']}/{count} | {summary['contextRecall']:.2%} | {summary['contextCec']}/{count} | "
        f"{k * count}/{summary['contextCount']} | {summary['evidenceEstimatedTokens']:,} | "
        f"{summary['budgetExcluded']} | {summary['requestFits']}/{count} | {semantic} |"
    )

(output / "results.json").write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf8")
(output / "summary.md").write_text("\n".join(table) + "\n", encoding="utf8")
