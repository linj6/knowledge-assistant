import hashlib
import http.client
import importlib.util
import json
import math
import re
import struct
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

OUT = Path("evaluation/p3-ret-06b4")
RAW = Path(".local/evaluation/p3-ret-06b4")
B3 = OUT.with_name("p3-ret-06b3")
B2 = OUT.with_name("p3-ret-06b2")
spec = importlib.util.spec_from_file_location("b3", B3 / "replay.py")
b3 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b3)
load, save = b3.load, b3.save
CASES = ["P3-MYSQL-02", "P3-MYSQL-05", "P3-MYSQL-10", "P3-MYSQL-09", "SPRING-02", "JAVA-01"]
HOST = "dashscope.aliyuncs.com"
ENDPOINT = "/api/v1/services/rerank/text-rerank/text-rerank"
PRICE = 0.5 / 1_000_000


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def freeze():
    prior = load(B3 / "protocol.json")
    for path, expected in prior["inputs"].items():
        assert digest(path) == expected, path
    protocol = dict(cases=CASES, inputs={p: digest(p) for p in [
        *prior["inputs"], (B3 / "results.json").as_posix(), (B3 / "protocol.json").as_posix(),
        "evaluation/p3-baseline-01a/gold.json", "evaluation/p3-baseline-01a/published-snapshot.json",
        "evaluation/p3-ret-05/gold.json", "evaluation/p3-ret-05/published-snapshots.json"]},
        model="qwen3-rerank", endpoint="https://" + HOST + ENDPOINT, timeoutSeconds=30,
        rrfK=60, poolA=20, poolB=40, finalTopK=5, evidenceTokens=4000, evidenceCharacters=16000,
        maxCalls=dict(rerank=12, embedding=0, chat=0, rewrite=0), returnDocuments=False,
        providerLimits=dict(documents=500, itemTokens=4000, requestTokens=120000,
                            modelCardMaxInput=30000),
        inputCnyPerMillionTokens=0.5, tieBreak="Rerank 同分保留 RRF 输入顺序",
        sources=["https://help.aliyun.com/zh/model-studio/rerank",
                 "https://help.aliyun.com/zh/model-studio/qwen3-rerank",
                 "https://help.aliyun.com/zh/model-studio/model-pricing"])
    path = OUT / "protocol.json"
    if path.exists():
        assert load(path) == protocol
    else:
        save(path, protocol)


def prepare():
    freeze()
    raw = load(b3.RAW)
    chunks = raw["chunks"]
    earlier = {r["questionId"]: r for r in load(B3 / "results.json")["rows"]}
    gold = {r["questionId"]: r for r in load(B2 / "results.json")}
    cases = []
    for qid in CASES:
        row, source = earlier[qid], gold[qid]
        old = row["inputs"]["C"]["runs"]["RRF"]
        vector, bm25 = (old["stages"][route]["ids"] for route in ("vector", "bm25"))
        ranking = b3.rank(vector, bm25, (1, 1))
        ids = [r["id"] for r in ranking]
        assert ranking == old["fusedRanking"] and ids[:20] == old["stages"]["fusion"]["ids"]
        assert len(vector) <= 20 and len(bm25) <= 20 and len(ids) <= 40
        assert len(set(vector)) == len(vector) and len(set(bm25)) == len(bm25)
        assert row["query"] == source["query"] and source["query"].strip()
        assert row["snapshotHash"] == source["snapshotHash"] and source["gold"]
        assert len(row["goldIds"]) == len(source["gold"])
        kb = chunks[ids[0]]["knowledge_base_id"]
        published = sorted((d["id"], d["active_version_id"]) for d in raw["published"]
                           if d["knowledge_base_id"] == kb)
        values = [kb, len(published), *(n for pair in published for n in pair)]
        assert hashlib.sha256(struct.pack(">" + "q" * len(values), *values)).hexdigest() == row["snapshotHash"]
        for cid in ids:
            c = chunks[cid]
            assert str(c["id"]) == cid and c["knowledge_base_id"] == kb
            assert (c["document_id"], c["index_version_id"]) in published
            assert c["content"].strip() and 0 <= c["source_start"] < c["source_end"]
        case = dict(questionId=qid, query=row["query"], snapshotHash=row["snapshotHash"],
                    goldIds=row["goldIds"], gold=source["gold"], vector=vector, bm25=bm25,
                    rrfRanking=ranking, prior=old["stages"], arms={})
        for arm, pool in (("A", ids[:20]), ("B", ids)):
            query = row["query"]
            docs = [chunks[cid]["content"] for cid in pool]
            # UTF-8 字节数用于输入预检代理量，估算费用以供应商 usage 校准。
            size = lambda s: len(s.encode("utf-8"))
            volume = len(docs) * size(query) + sum(map(size, docs))
            item = max(map(size, [query, *docs]))
            request = dict(model="qwen3-rerank", input=dict(query=query, documents=docs),
                           parameters=dict(top_n=len(pool), return_documents=False))
            case["arms"][arm] = dict(ids=pool, count=len(pool), request=request,
                inputCoverage=b3.original.coverage(pool, source["gold"], chunks),
                inputUtf8Bytes=volume, largestItemUtf8Bytes=item, estimatedCny=volume * PRICE,
                fusionExcluded=ids[len(pool):], clientTruncated=False)
        cases.append(case)
    return cases, chunks


def invoke(case, arm, config):
    entry = case["arms"][arm]
    base = RAW / (case["questionId"] + "-" + arm)
    request = base.with_suffix(".request.json")
    body = json.dumps(entry["request"], ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    assert entry["largestItemUtf8Bytes"] <= 4000 and entry["inputUtf8Bytes"] <= 120000
    if not request.exists():
        if config is None:
            raise FileNotFoundError(request)
        assert len(list(RAW.glob("*.request.json"))) < 12
        with request.open("xb") as stream:
            stream.write(body)
        match = re.search(r"(?ms)^  rerank:\s*\n((?:^    [^\n]*\n?)+)", config)
        settings = dict(line.strip().split(":", 1) for line in match[1].splitlines() if ":" in line)
        assert settings["endpoint"].strip() == "https://" + HOST + ENDPOINT
        assert settings["model"].strip() == "qwen3-rerank"
        key = settings["api-key"].strip().strip("'\042")
        assert key.startswith("sk-")
        started = time.monotonic()
        connection = http.client.HTTPSConnection(HOST, timeout=30)
        try:
            connection.request("POST", ENDPOINT, body, {"Content-Type": "application/json",
                                                       "Authorization": "Bearer " + key})
            response = connection.getresponse()
            base.with_suffix(".response.json").write_bytes(response.read())
            save(base.with_suffix(".meta.json"), dict(status=response.status,
                 elapsedMs=round((time.monotonic() - started) * 1000)))
        finally:
            connection.close()
    assert request.read_bytes() == body
    meta = load(base.with_suffix(".meta.json"))
    assert meta["status"] == 200, (base.name, meta["status"])
    data = load(base.with_suffix(".response.json"))
    ranked = data["output"]["results"]
    assert "code" not in data and len(ranked) == len(entry["ids"])
    assert all(type(r["index"]) is int and type(r["relevance_score"]) in (int, float)
               and math.isfinite(r["relevance_score"]) and 0 <= r["relevance_score"] <= 1 for r in ranked)
    assert sorted(r["index"] for r in ranked) == list(range(len(entry["ids"])))
    ranked.sort(key=lambda r: (-r["relevance_score"], r["index"]))
    usage = data.get("usage", {})
    tokens = usage.get("total_tokens")
    return dict(requestId=data.get("request_id"), usage=usage,
                listPriceCny=tokens * PRICE if tokens is not None else None, **meta,
                ranking=[dict(id=entry["ids"][r["index"]], inputRank=r["index"] + 1,
                              score=r["relevance_score"]) for r in ranked])


def context(final, chunks, classpath):
    names = dict(id="chunkId", knowledge_base_id="knowledgeBaseId", document_id="documentId",
                 index_version_id="indexVersionId", source_start="sourceStart", source_end="sourceEnd",
                 heading_path="headingPath", content="content")
    records = [dict({target: chunks[cid][key] for key, target in names.items()}, finalRank=i)
               for i, cid in enumerate(final, 1)]
    proc = subprocess.run(["java", "-cp", classpath, str(OUT / "Assemble.java")],
                          input=json.dumps(records, ensure_ascii=False).encode("utf-8"),
                          capture_output=True, check=True)
    result = json.loads(proc.stdout)
    assert result["tokens"] <= 4000 and len(final) - len(result["ids"]) == result["excluded"]
    return result


def main():
    if sys.argv[1:] not in ([], ["pilot"], ["all"], ["replay"]):
        raise SystemExit("usage: run.py [pilot|all|replay]")
    cases, chunks = prepare()
    RAW.mkdir(parents=True, exist_ok=True)
    totals = []
    for case in cases:
        totals.append(dict(questionId=case["questionId"], arms={
            k: {p: v for p, v in arm.items() if p != "request"} for k, arm in case["arms"].items()}))
    save(OUT / "preflight.json", totals)
    if len(sys.argv) == 1:
        for row in totals:
            print(row["questionId"], [(a["count"], a["inputUtf8Bytes"], a["largestItemUtf8Bytes"])
                                       for a in row["arms"].values()])
        return
    report = next(Path("target/surefire-reports").glob("TEST-*.xml"))
    classpath = ET.parse(report).find(".//property[@name='java.class.path']").attrib["value"]
    config = None
    if sys.argv[1] != "replay":
        config = Path("config/application-local.yml").read_text(encoding="utf-8-sig")
    if sys.argv[1] == "all":
        assert all((RAW / f"P3-MYSQL-02-{arm}.meta.json").exists() for arm in ("A", "B"))
    # 用已有冻结结果校验生产装配入口及预算，再发送首个在线请求。
    for case in cases:
        assert context(case["prior"]["final"]["ids"], chunks, classpath)["ids"] == case["prior"]["context"]["ids"]
    output = []
    for case in cases[:1] if sys.argv[1] == "pilot" else cases:
        row = {k: v for k, v in case.items() if k != "arms"}
        row["arms"] = {}
        for arm, entry in case["arms"].items():
            same = arm == "B" and entry["request"] == case["arms"]["A"]["request"]
            result = row["arms"]["A"]["rerank"] if same else invoke(case, arm, config)
            ordered = [r["id"] for r in result["ranking"]]
            final = ordered[:5]
            assembled = context(final, chunks, classpath)
            cover = lambda ids: b3.original.coverage(ids, case["gold"], chunks)
            row["arms"][arm] = dict({k: v for k, v in entry.items() if k != "request"},
                rerank=result, reusedFrom="A" if same else None, finalIds=final,
                rerankCoverage=cover(ordered), finalCoverage=cover(final),
                context=assembled, contextCoverage=cover(assembled["ids"]),
                budgetExcluded=[cid for cid in final if cid not in assembled["ids"]],
                semanticReview=dict(status="PENDING_INDEPENDENT_REVIEW", complete=None))
        a, b = row["arms"].values()
        added = set(b["ids"]) - set(a["ids"])
        row["comparison"] = dict(addedPoolInFinal=[cid for cid in b["finalIds"] if cid in added],
            addedPoolInContext=[cid for cid in b["context"]["ids"] if cid in added],
            displacedFinal=[cid for cid in a["finalIds"] if cid not in b["finalIds"]],
            displacedContext=[cid for cid in a["context"]["ids"] if cid not in b["context"]["ids"]],
            goldRankChanges={stage: list(zip(a[stage]["goldCompleteRanks"], b[stage]["goldCompleteRanks"]))
                             for stage in ("inputCoverage", "rerankCoverage", "finalCoverage", "contextCoverage")})
        output.append(row)
        print(case["questionId"], [(x["finalCoverage"]["goldRecall"], x["contextCoverage"]["goldRecall"])
                                    for x in row["arms"].values()], flush=True)
    save(OUT / ("pilot.json" if sys.argv[1] == "pilot" else "results.json"), output)


if __name__ == "__main__":
    main()
