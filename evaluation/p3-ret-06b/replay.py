import hashlib
import json
import struct
import subprocess
from collections import defaultdict
from pathlib import Path
from urllib.request import Request, urlopen

OUT = Path("evaluation/p3-ret-06b")
RAW = Path(".local/evaluation/p3-ret-06b")


def load(path):
    return json.loads(Path(path).read_bytes())


def save(path, value):
    Path(path).write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf8")


def pg(query):
    sql = "BEGIN READ ONLY;\nSELECT coalesce(json_agg(row_to_json(t)), '[]') FROM (" + query + ") t;\nROLLBACK;\n"
    result = subprocess.run(
        ["docker", "exec", "-i", "-e", "PGCLIENTENCODING=UTF8", "knowledge-assistant-postgres-1",
         "sh", "-c", 'psql -XqAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'],
        input=sql.encode(), stdout=subprocess.PIPE, check=True)
    return json.loads(result.stdout)


def es(path, payload):
    request = Request("http://127.0.0.1:9200/ka-chunks-v1/" + path, json.dumps(payload).encode(),
                      {"Content-Type": "application/json"})
    with urlopen(request, timeout=30) as response:
        return json.load(response)


def fusion(vector, bm25):
    scores = defaultdict(float)
    for ids in (vector, bm25):
        for rank, chunk in enumerate(ids, 1):
            scores[chunk] += 1 / (60 + rank)
    return sorted(scores, key=lambda chunk: (-scores[chunk], int(chunk)))[:20]


def reserve(pool, vector, bm25, both):
    # 只检查各路第一名。已经进入 Final 的候选保持原顺序。
    final = pool[:5]
    heads = [ids[0] for ids in (vector, bm25)[:2 if both else 1] if ids]
    promoted = list(dict.fromkeys(chunk for chunk in heads if chunk not in final))
    protected = set(heads)
    for _ in range(max(0, len(final) + len(promoted) - 5)):
        final.remove(next(chunk for chunk in reversed(final) if chunk not in protected))
    return (promoted + final + [chunk for chunk in pool if chunk not in promoted + final])[:5]


def context(final, chunks):
    selected = []
    evidence = []
    tokens = 3
    for chunk in final:
        row = chunks[chunk]
        trial = evidence + [dict(evidenceId=f"E{len(evidence) + 1}",
                                 headingPath=row["heading_path"], content=row["content"])]
        body = json.dumps(trial, ensure_ascii=False, separators=(",", ":"))
        estimate = (len(body) * 6 + 4) // 5
        if estimate <= 4000 and len(body.encode("utf-16-le")) // 2 <= 16000:
            evidence, tokens = trial, estimate
            selected.append(chunk)
    return selected, tokens


def coverage(ids, spans, chunks):
    ranks = []
    for span in spans:
        if "chunkId" in span:
            chunk = str(span["chunkId"])
            ranks.append(ids.index(chunk) + 1 if chunk in ids else None)
            continue
        start, end = span["sourceStart"], span["sourceEnd"]
        intervals = []
        rank_found = None
        for rank, chunk in enumerate(ids, 1):
            row = chunks[chunk]
            if row["document_id"] != span["documentId"]:
                continue
            intervals.append((row["source_start"], row["source_end"]))
            cursor = start
            for left, right in sorted(intervals):
                if left <= cursor:
                    cursor = max(cursor, right)
            if cursor >= end:
                rank_found = rank
                break
        ranks.append(rank_found)
    recall = sum(rank is not None for rank in ranks) / len(ranks)
    return dict(goldCompleteRanks=ranks, goldRecall=recall, intervalCompleteCoverage=int(recall == 1))


def main():
    mysql = load("evaluation/p3-baseline-01a/gold.json")
    cross = load("evaluation/p3-ret-05/gold.json")
    historical = load("evaluation/p3-baseline-01b/results.json")
    ret05 = load("evaluation/p3-ret-05/results.json")
    paths = [
        "p3-baseline-01a/gold.json", "p3-baseline-01a/published-snapshot.json",
        "p3-baseline-01b/results.json", "p3-ret-05/gold.json",
        "p3-ret-05/published-snapshots.json", "p3-ret-05/results.json",
    ]
    freeze = dict(
        inputs={p: hashlib.sha256((Path("evaluation") / p).read_bytes()).hexdigest() for p in paths},
        tuning=["P3-MYSQL-01", "P3-MYSQL-02"],
        independent=[q["questionId"] for q in mysql["questions"][2:] + cross],
        exactTerms=["P3-MYSQL-06", "P3-MYSQL-09", "SPRING-02"],
        vectorTopK=20, bm25TopK=20, rrfK=60, fusionTopK=20, finalTopK=5,
        evidenceTokens=4000, evidenceCharacters=16000,
        bm25={"OR": {}, "MSM": {"minimum_should_match": "2<-25%"},
              "PHRASE": {"phraseBoost": 2}},
        reserve=["VECTOR_HEAD_1", "VECTOR_AND_BM25_HEAD_1"],
        coverage="Gold 按区间并集完整覆盖，RET-05 按冻结 chunk ID。另行评审语义完整覆盖。",
        combinationGate="两项分别恢复关键证据且无独立验证题覆盖退化后才运行组合"
    )
    frozen_path = OUT / "protocol.json"
    if frozen_path.exists():
        assert load(frozen_path) == freeze
    else:
        save(frozen_path, freeze)

    kb = mysql["knowledgeBaseId"]
    mysql_snap = load("evaluation/p3-baseline-01a/published-snapshot.json")
    snapshots = {key: (value["snapshotHash"], [(d["id"], d["active_version_id"]) for d in value["documents"]])
                 for key, value in load("evaluation/p3-ret-05/published-snapshots.json").items()}
    snapshots[kb] = mysql_snap["snapshotHash"], [
        (int(d["documentId"]), int(d["indexVersionId"])) for d in mysql_snap["documents"]]
    kb_list = ",".join(snapshots)
    published = pg(f"SELECT d.id, d.knowledge_base_id, d.active_version_id FROM document d JOIN document_index_version v ON v.id=d.active_version_id "
                   f"WHERE v.status='PUBLISHED' AND d.knowledge_base_id IN ({kb_list})")
    for key, (digest, expected) in snapshots.items():
        actual = sorted((d["id"], d["active_version_id"]) for d in published
                        if str(d["knowledge_base_id"]) == key)
        assert actual == sorted(expected), (key, actual)
        longs = [int(key), len(actual)] + [i for pair in actual for i in pair]
        assert hashlib.sha256(struct.pack(">" + "q" * len(longs), *longs)).hexdigest() == digest
    chunks = {str(d["id"]): d for d in pg(
        "SELECT id, knowledge_base_id, document_id, index_version_id, content, source_start, source_end, "
        f"heading_path FROM document_chunk WHERE knowledge_base_id IN ({kb_list})")}
    trace = pg("SELECT trace #> '{retrieval,diagnostics}' AS diagnostics, trace->'retrieval'->'finalChunkIds' AS final, trace->'context'->'evidence' AS evidence FROM rag_trace "
               "WHERE assistant_message_id=2128327822255915010")[0]
    assert trace["diagnostics"]["snapshotHash"] == snapshots[kb][0]
    archive = {}
    output = []
    doc_ids = {d["path"]: int(d["documentId"]) for d in mysql["sources"]}
    for q in mysql["questions"] + cross:
        qid = q["questionId"]
        is_mysql = qid.startswith("P3-MYSQL-")
        key = kb if is_mysql else q["knowledgeBaseId"]
        digest, versions = snapshots[key]
        filters = [{"term": {"knowledge_base_id": key}},
                   {"terms": {"index_version_id": [str(v) for _, v in versions]}}]
        if is_mysql:
            source = "RET-06A real trace" if qid == "P3-MYSQL-02" else "BASELINE-01B shared candidates"
            archived = next(r["candidateIds"] for r in historical["questions"] if r["questionId"] == qid)
            spans = [dict(e, documentId=doc_ids[e["path"]]) for e in q["evidence"]]
            diagnostics = trace["diagnostics"] if qid == "P3-MYSQL-02" else None
            assert historical["snapshotHash"] == digest
        else:
            source = "RET-05 shared diagnostic stages"
            row = next(r for r in ret05["runs"] if r["questionId"] == qid and r["group"] == "A")
            diagnostics = row["retrieval"]
            spans = q["evidence"]
            assert q["snapshotHash"] == digest
        if diagnostics:
            assert diagnostics["snapshotHash"] == digest
            stages = {s["phase"]: s["candidates"] for s in diagnostics["stages"]}
            archived = {phase: [str(c["chunkId"]) for c in items] for phase, items in stages.items()}
            archived["FINAL"] = [str(c) for c in trace["final"]] if is_mysql else archived["FUSION"][:5]
            archived["CONTEXT"] = ([str(c["chunkId"]) for c in row["context"]] if not is_mysql
                                   else [str(c["chunkId"]) for c in trace["evidence"]])
        vector = archived["VECTOR"]
        assert len(vector) == min(20, sum(d["index_version_id"] in {v for _, v in versions}
                                         for d in chunks.values()))
        assert all(chunks[c]["index_version_id"] in {v for _, v in versions} for c in vector)
        baseline = archived["BM25"]
        assert fusion(vector, baseline) == archived["FUSION"]
        assert archived["FINAL"] == archived["FUSION"][:5]
        assert all(chunks[c]["index_version_id"] in {v for _, v in versions} for c in baseline)
        assert context(archived["FINAL"], chunks)[0] == archived["CONTEXT"], qid
        query = q["query"]
        raw = {"archived": archived, "diagnostics": diagnostics, "queries": {}}
        archive[qid] = raw
        ranked = {}
        for name, options in freeze["bm25"].items():
            match = {"query": query, **(options if name == "MSM" else {})}
            clause = dict(must=[{"match": {"content": match}}], filter=filters)
            if name == "PHRASE":
                clause["should"] = [{"match_phrase": {"content": {"query": query, "boost": 2}}}]
            dsl = dict(size=250, track_total_hits=True, query={"bool": clause},
                       sort=[{"_score": "desc"}, {"chunk_id": "asc"}], _source=["chunk_id", "index_version_id"])
            response = es("_search?allow_partial_search_results=false", dsl)
            assert not response["timed_out"] and not response["_shards"]["failed"]
            raw["queries"][name] = dict(request=dsl, response=response)
            ranked[name] = [(h["_source"]["chunk_id"], h["_score"]) for h in response["hits"]["hits"]]
        current_or = [c for c, _ in ranked["OR"][:20]]
        assert current_or == baseline, qid
        arms = {"VECTOR": ([], [], vector[:5]), "ARCHIVED_RRF": (baseline, archived["FUSION"], archived["FINAL"])}
        for mode in ("OR", "MSM", "PHRASE"):
            ids = [c for c, _ in ranked[mode][:20]]
            pool = fusion(vector, ids)
            arms[mode + "_RRF"] = (ids, pool, pool[:5])
        for name, both in (("VECTOR_HEAD_1", False), ("VECTOR_AND_BM25_HEAD_1", True)):
            pool = archived["FUSION"]
            arms[name] = (baseline, pool, reserve(pool, vector, baseline, both))
        runs = {}
        for name, (bm25, pool, final) in arms.items():
            ctx, tokens = context(final, chunks)
            runs[name] = dict(
                stages={phase: dict(ids=ids, **coverage(ids, spans, chunks))
                        for phase, ids in dict(vector=vector, bm25=bm25, fusion=pool,
                                               recallUnion=list(dict.fromkeys(vector + bm25)), final=final, context=ctx).items()},
                finalAdded=[c for c in final if c not in archived["FINAL"]],
                finalRemoved=[c for c in archived["FINAL"] if c not in final],
                evidenceEstimatedTokens=tokens, budgetExcluded=len(final) - len(ctx),
                contextSemanticCompleteCoverage=None)
        output.append(dict(questionId=qid, query=query, snapshotHash=digest, vectorSource=source,
                           goldIds=[e.get("evidenceId", str(e.get("chunkId"))) for e in spans],
                           currentEsMatchesHistoricalTop20=current_or == baseline,
                           keywordRanks={mode: [{"id": c, "score": s} for c, s in hits]
                                         for mode, hits in ranked.items()}, runs=runs))
    save(RAW / "inputs.json", dict(queries=archive, chunks=chunks, published=published, traceRetrieval=trace))
    save(OUT / "results.json", output)


if __name__ == "__main__":
    RAW.mkdir(parents=True, exist_ok=True)
    main()
