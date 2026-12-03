"""从冻结归档离线复算 CTX-03。首次运行以只读事务导出相关发布版本。"""
import hashlib
import json
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
EVAL = HERE.parent
RAW = EVAL.parent / ".local/evaluation"
CACHE = RAW / "p3-ctx-03-chunks.json"
IDS = {"P3-MYSQL-" + n for n in ("01", "02", "06", "08", "09", "10")}
FIELDS = ("chunkId", "documentId", "indexVersionId", "sourceStart", "sourceEnd", "headingPath", "content")


def load(path):
    return json.loads(path.read_bytes())


def dump(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def estimate(value, overhead=0):
    return ((len(value) + overhead) * 120 + 99) // 100


def export(versions):
    sql = """
    begin read only;
    select row_to_json(t) from (
        select c.id as "chunkId", v.document_id as "documentId",
               v.id as "indexVersionId", c.source_start as "sourceStart",
               c.source_end as "sourceEnd", c.heading_path as "headingPath", c.content
        from document_chunk c join document_index_version v on v.id=c.index_version_id
        where v.status='PUBLISHED' and v.id in (%s)
        order by v.id, c.source_start
    ) t;
    rollback;
    """ % ",".join(str(int(v)) for v in sorted(versions))
    result = subprocess.run(
        ["docker", "exec", "-i", "knowledge-assistant-postgres-1", "sh", "-c",
         'psql -XqAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'],
        input=sql.encode(), capture_output=True, check=True,
    )
    CACHE.write_text(dump([json.loads(line) for line in result.stdout.splitlines()]), encoding="utf-8")


def snapshot_sources():
    mysql = load(EVAL / "p3-baseline-01a/published-snapshot.json")["documents"]
    cross = load(EVAL / "p3-ret-05/published-snapshots.json")
    return {
        int(d["indexVersionId"]): (int(d["documentId"]), d["expectedChunks"], d["sourceSha256"], d["path"])
        for d in mysql if d["status"] == "PUBLISHED"
    } | {
        d["active_version_id"]: (d["id"], d["expected_chunk_count"], d["content_hash"], d["filename"])
        for snapshot in cross.values() for d in snapshot["documents"] if d["status"] == "PUBLISHED"
    }


def cases():
    mysql = load(EVAL / "p3-baseline-01a/gold.json")
    cross = load(EVAL / "p3-ret-05/gold.json")
    ret03 = {q["questionId"]: q for q in load(EVAL / "p3-ret-03/results.json")["questions"]}
    ret05 = {r["questionId"]: r for r in load(EVAL / "p3-ret-05/results.json")["runs"] if r["group"] == "B"}
    for q in mysql["questions"] + cross:
        qid = q["questionId"]
        if qid in IDS:
            path = RAW / "p3-ret-03" / (qid + "-B.json")
            assert hashlib.sha256(path.read_bytes()).hexdigest() == ret03[qid]["variants"]["B"]["archiveSha256"]
            data = load(path)
            yield q, list(map(int, data["assembly"]["finalIds"])), data["request"], data["assembly"]["gold"], list(map(int, data["assembly"]["contextIds"]))
        elif q in cross:
            path = RAW / "p3-ret-05" / (qid + "-B.json")
            assert hashlib.sha256(path.read_bytes()).hexdigest() == ret05[qid]["rawSha256"]
            execution = load(path)["execution"]
            trace = execution["trace"]
            assert trace["retrieval"]["diagnostics"]["snapshotHash"] == q["snapshotHash"]
            final = trace["retrieval"]["finalChunkIds"]
            selected = [c["chunkId"] for c in execution["context"]["selectedEvidence"]]
            yield q, final, trace["modelCalls"][0], load(path.with_suffix(".scores.json")), selected


def model_evidence(rows):
    return [
        dict(evidenceId=f"E{i}", headingPath=row["headingPath"], content=row["content"])
        for i, row in enumerate(rows, 1)
    ]


def coordinates(row):
    return {(row["indexVersionId"], p) for p in range(row["sourceStart"], row["sourceEnd"])}


def assemble(candidates, budget, trim=False):
    selected, seen, excluded = [], set(), []
    for chunk in candidates:
        positions = coordinates(chunk)
        row = dict(chunk)
        if trim and positions & seen:
            novel = sorted(p for v, p in positions - seen)
            if not novel:
                continue
            # 仅保留连续区间。原始 Chunk 身份与实际注入范围分别归档。
            if len(novel) != novel[-1] - novel[0] + 1:
                excluded.append(chunk["chunkId"])
                continue
            start, end = novel[0], novel[-1] + 1
            row.update(sourceStart=start, sourceEnd=end,
                       content=chunk["content"][start-chunk["sourceStart"]:end-chunk["sourceStart"]])
        encoded = dump(model_evidence(selected + [row]))
        if estimate(encoded) > budget or len(encoded.encode("utf-16-le")) // 2 > 16000:
            excluded.append(chunk["chunkId"])
            continue
        selected.append(row)
        seen |= positions
    return selected, excluded


def metrics(rows, spans):
    covered = set().union(*(coordinates(row) for row in rows))
    count = sum(span <= covered for span in spans)
    total = sum(len(coordinates(row)) for row in rows)
    return dict(goldHits=count, goldTotal=len(spans), recall=count/len(spans),
                cec=count == len(spans), duplicateCodePoints=total-len(covered),
                duplicateRatio=(total-len(covered))/total if total else 0)


def main():
    data = list(cases())
    documents = snapshot_sources()
    # 首次导出发布快照中的版本，后续用相同文件离线复算。
    if not CACHE.exists():
        export(documents)
    chunks = load(CACHE)
    by_id = {c["chunkId"]: c for c in chunks}
    by_version, sources = {}, {}
    for chunk in chunks:
        by_version.setdefault(chunk["indexVersionId"], []).append(chunk)
    needed = {by_id[c]["indexVersionId"] for _, ids, _, _, _ in data for c in ids}
    gold_sources = {(span["sourceSha256"], span["path"]) for q, *_ in data for span in q["evidence"]}
    needed.update(v for v, source in documents.items() if source[2:] in gold_sources)
    for version in needed:
        group = by_version[version]
        doc, count, digest, _ = documents[version]
        assert len(group) == count
        source = ""
        for row in group:
            a, b = row["sourceStart"], row["sourceEnd"]
            assert row["documentId"] == doc and len(row["content"]) == b-a
            assert a <= len(source) and source[a:b] == row["content"][:len(source)-a]
            source += row["content"][len(source)-a:]
        assert hashlib.sha256(source.encode()).hexdigest() == digest
        sources[version] = source

    results = []
    for q, ids, request, historical, historical_ids in data:
        final = [{key: by_id[c][key] for key in FIELDS} for c in ids]
        system, user = (m["content"]["value"] for m in request["messages"])
        assert not any(m["content"]["truncated"] for m in request["messages"])
        baseline, excluded = assemble(final, 4000)
        assert [c["chunkId"] for c in baseline] == historical_ids
        assert '{"question":' + dump(q["query"]) + ',"evidence":' + dump(model_evidence(baseline)) + '}' == user
        assert estimate(system+user, 64) == request["estimatedInputTokens"]
        spans = []
        for span in q["evidence"]:
            version = next(v for v, d in documents.items()
                           if d[2:] == (span["sourceSha256"], span["path"]))
            a, b = span["sourceStart"], span["sourceEnd"]
            assert sources[version][a:b] == span["quote"]
            spans.append({(version, p) for p in range(a,b)})
        final_score = metrics(final, spans)
        base_score = metrics(baseline, spans)
        for prefix, score in (("final", final_score), ("context", base_score)):
            assert score["recall"] == historical[prefix+"Recall"]
            assert score["cec"] == historical[prefix+"Cec"]

        seen = set(historical_ids)
        neighbors = []
        for seed in baseline:
            group = by_version[seed["indexVersionId"]]
            i = next(i for i, c in enumerate(group) if c["chunkId"] == seed["chunkId"])
            for j in (i-1, i+1):
                if 0 <= j < len(group) and group[j]["chunkId"] not in seen:
                    row = group[j]
                    neighbors.append(dict(row, seedChunkId=seed["chunkId"], direction=j-i))
                    seen.add(row["chunkId"])
        row = dict(questionId=q["questionId"], facts=q.get("requiredFacts", q.get("necessaryFacts")),
                   final=final, finalScore=final_score, neighborCandidates=neighbors,
                   neighborCoverageWithoutBudget=metrics(baseline + neighbors, spans),
                   historicalInputTokens=request["usage"]["inputTokens"], variants={})
        for name, (items, rejected) in {
            "baseline": (baseline, excluded),
            "neighbors": assemble(baseline + neighbors, 4000),
            "dedup": assemble(final, 4000, trim=True),
            "budget5000": assemble(final, 5000),
        }.items():
            evidence = dump(model_evidence(items))
            input_est = estimate(system+'{"question":'+dump(q["query"])+',"evidence":'+evidence+'}', 64)
            for item in items:
                original = by_id[item["chunkId"]]
                item["originalSourceStart"] = original["sourceStart"]
                item["originalSourceEnd"] = original["sourceEnd"]
                assert item["content"] == sources[item["indexVersionId"]][item["sourceStart"]:item["sourceEnd"]]
            row["variants"][name] = dict(**metrics(items, spans), evidence=items, rejected=rejected,
                                         evidenceEstimate=estimate(evidence), requestEstimateWithOutput=input_est+1024,
                                         fits=input_est+1024 <= 12000)
        results.append(row)
    (HERE / "results.json").write_text(json.dumps(results, ensure_ascii=False, indent=2)+"\n", encoding="utf-8")


if __name__ == "__main__":
    main()
