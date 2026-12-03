import hashlib
import importlib.util
import json
import math
from pathlib import Path
from statistics import mean

OUT = Path("evaluation/p3-ret-06b3")
SOURCE = Path("evaluation/p3-ret-06b")
RAW = Path(".local/evaluation/p3-ret-06b/inputs.json")
spec = importlib.util.spec_from_file_location("ret06b", SOURCE / "replay.py")
original = importlib.util.module_from_spec(spec)
spec.loader.exec_module(original)
load, save = original.load, original.save

WEIGHTS = {"RRF": (1, 1), "RRF_VECTOR_2": (2, 1), "RRF_BM25_2": (1, 2)}
PHASES = ("union", "fusion", "final", "context")


def normalize(values, lower_is_better):
    if not values:
        return {}
    assert all(math.isfinite(value) for value in values.values())
    low, high = min(values.values()), max(values.values())
    if high == low:
        # 相同得分的已命中候选保留相同正贡献，缺席仍为零。
        return dict.fromkeys(values, 1.0)
    return {cid: ((high - value) if lower_is_better else (value - low)) / (high - low)
            for cid, value in values.items()}


def rank(vector, bm25, weights=None, distances=None, scores=None):
    if weights:
        left = {cid: weights[0] / (60 + i) for i, cid in enumerate(vector, 1)}
        right = {cid: weights[1] / (60 + i) for i, cid in enumerate(bm25, 1)}
    else:
        left, right = normalize(distances, True), normalize(scores, False)
    merged = {cid: left.get(cid, 0) + right.get(cid, 0) for cid in left.keys() | right.keys()}
    return [dict(id=cid, score=merged[cid], vectorContribution=left.get(cid, 0),
                 bm25Contribution=right.get(cid, 0))
            for cid in sorted(merged, key=lambda cid: (-merged[cid], int(cid)))]


def evaluate(ordered, union, vector, bm25, spans, chunks):
    pool = [x["id"] for x in ordered[:20]]
    final = pool[:5]
    ctx, tokens = original.context(final, chunks)
    stages = {name: dict(ids=ids, **original.coverage(ids, spans, chunks)) for name, ids in
              dict(vector=vector, bm25=bm25, union=union, fusion=pool, final=final, context=ctx).items()}
    first_loss = []
    for counts in zip(*(stages[p]["goldCompleteRanks"] for p in PHASES)):
        first_loss.append(next((phase for phase, coverage in zip(PHASES, counts) if coverage is None), None))
    return dict(stages=stages, firstLoss=first_loss, fusedRanking=ordered,
                budgetExcluded=[cid for cid in final if cid not in ctx], evidenceEstimatedTokens=tokens,
                contextOrigin=dict(vectorOnly=len(set(ctx) & (set(vector) - set(bm25))),
                                   bm25Only=len(set(ctx) & (set(bm25) - set(vector))),
                                   shared=len(set(ctx) & set(vector) & set(bm25))))


def check_math():
    assert normalize({}, True) == {}
    assert normalize({"1": 0, "2": 0}, False) == {"1": 1, "2": 1}
    assert normalize({"1": 0, "2": 2}, True) == {"1": 1, "2": 0}
    assert normalize({"1": 0, "2": 2}, False) == {"1": 0, "2": 1}
    assert [r["id"] for r in rank(["12"], ["2"], (1, 1))] == ["2", "12"]
    assert rank([], ["2"], distances={}, scores={"2": 0})[0]["vectorContribution"] == 0


def main():
    check_math()
    b2path = Path("evaluation/p3-ret-06b2/results.json")
    inputs = [SOURCE / "results.json", b2path, RAW]
    freeze = dict(inputs={p.as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in inputs},
                  vectorTopK=20, bm25TopK=20, fusionTopK=20, finalTopK=5, evidenceTokens=4000,
                  evidenceCharacters=16000, rrfK=60, weights=WEIGHTS,
                  scoreFusion="等权相加。各路独立 min-max，向量距离反向，缺席为 0，等值时已命中均为 1。",
                  tieBreak="分数降序，同分按数值 chunk ID 升序。",
                  scope="同快照原16题可严格融合；仅实存距离的7题可做分数融合。3道新增题排除。",
                  recommendationRule="看逐题及总体 Context Gold、语义草案、精确术语及跨专题退化、双路互补覆盖。分数融合子集单列。")
    protocol = OUT / "protocol.json"
    if protocol.exists():
        assert load(protocol) == json.loads(json.dumps(freeze))
    else:
        save(protocol, freeze)
    raw = load(RAW)
    chunks = raw["chunks"]
    prior = {q["questionId"]: q for q in load(SOURCE / "results.json")}
    rows, excluded = [], []
    for q in load(b2path):
        qid = q["questionId"]
        if qid not in prior:
            excluded.append(dict(questionId=qid, reason="NO_FROZEN_VECTOR"))
            continue
        reference = prior[qid]
        assert q["snapshotHash"] == reference["snapshotHash"]
        vector = reference["runs"]["VECTOR"]["stages"]["vector"]["ids"]
        diagnostics = raw["queries"][qid]["diagnostics"]
        distances = None
        if diagnostics:
            assert diagnostics["snapshotHash"] == q["snapshotHash"]
            actual = next(s["candidates"] for s in diagnostics["stages"] if s["phase"] == "VECTOR")
            distances = {str(c["chunkId"]): c["score"] for c in actual}
            assert list(distances) == vector
            assert list(distances.values()) == sorted(distances.values())
        row = dict(questionId=qid, query=q["query"], snapshotHash=q["snapshotHash"], exactTerm=q["exactTerm"],
                   group=q["group"], vectorDistances=distances, goldIds=reference["goldIds"],
                   vectorReference=dict(contextIds=reference["runs"]["VECTOR"]["stages"]["context"]["ids"],
                                        contextGoldRecall=reference["runs"]["VECTOR"]["stages"]["context"]["goldRecall"]),
                   inputs={})
        for arm in ("A", "C"):
            b2 = q["arms"][arm]
            scores = {s["id"]: s["score"] for s in b2["ranking"][:20]}
            bm25 = list(scores)
            assert all(math.isfinite(s) and s >= 0 for s in scores.values())
            assert list(scores.values()) == sorted(scores.values(), reverse=True)
            union = list(dict.fromkeys(vector + bm25))
            assert len(vector) <= 20 and len(set(vector)) == len(vector) and len(union) <= 40
            runs = {name: evaluate(rank(vector, bm25, weights), union, vector, bm25, q["gold"], chunks)
                    for name, weights in WEIGHTS.items()}
            if distances is not None:
                runs["MINMAX"] = evaluate(rank(vector, bm25, distances=distances, scores=scores),
                                           union, vector, bm25, q["gold"], chunks)
            for phase in ("fusion", "final", "context"):
                assert runs["RRF"]["stages"][phase]["ids"] == b2["hybrid"]["stages"][phase]["ids"]
                assert runs["RRF"]["stages"][phase]["goldRecall"] == b2["hybrid"]["stages"][phase]["goldRecall"]
            for run in runs.values():
                assert run["evidenceEstimatedTokens"] <= 4000
                coverages = [run["stages"][p]["goldRecall"] for p in PHASES]
                assert coverages == sorted(coverages, reverse=True)
                run["contextGoldDelta"] = round(coverages[-1] - runs["RRF"]["stages"]["context"]["goldRecall"], 8)
            row["inputs"][arm] = dict(bm25Scores=scores, runs=runs)
        rows.append(row)
    save(OUT / "results.json", dict(rows=rows, excluded=excluded))
    assert len(rows) == 16 and len(excluded) == 3


if __name__ == "__main__":
    main()
