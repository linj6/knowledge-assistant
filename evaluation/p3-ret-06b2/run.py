import hashlib
import importlib.util
import json
import struct
from collections import Counter, defaultdict
from pathlib import Path
from statistics import mean, median
from urllib.request import Request, urlopen
from uuid import uuid4

OUT = Path("evaluation/p3-ret-06b2")
RAW = Path(".local/evaluation/p3-ret-06b2")
PROD = "ka-chunks-v1"
spec = importlib.util.spec_from_file_location("ret06b", "evaluation/p3-ret-06b/replay.py")
replay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(replay)
load, save = replay.load, replay.save


def es(path, body=None, method="GET"):
    data = None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode())
    content_type = "application/x-ndjson" if isinstance(body, bytes) else "application/json"
    req = Request("http://127.0.0.1:9200/" + path, data, {"Content-Type": content_type}, method=method)
    with urlopen(req, timeout=60) as response:
        return json.load(response)


def search(index, query, size=250):
    return es(index + "/_search?allow_partial_search_results=false", dict(
        size=size, track_total_hits=True, query=query, _source=False,
        sort=[{"_score": "desc"}, {"chunk_id": "asc"}]), "POST")


def lexical(query, arm, kb, versions):
    filters = [{"term": {"knowledge_base_id": kb}}, {"terms": {"index_version_id": versions}}]
    if arm == "C":
        return {"bool": dict(filter=filters, minimum_should_match=1, should=[
            {"match": {field: {"query": query, "boost": boost}}}
            for field, boost in (("content", 1), ("document_title", 0.2), ("section_path", 0.35))])}
    field = "retrieval_text" if arm == "B" else "content"
    return {"bool": dict(filter=filters, must=[{"match": {field: query}}])}


def metadata(chunks, docs):
    by_doc = defaultdict(list)
    for chunk in chunks.values():
        by_doc[chunk["document_id"], chunk["index_version_id"]].append(chunk)
    fields, stats = {}, Counter()
    for (doc, _), rows in by_doc.items():
        rows.sort(key=lambda row: row["source_start"])
        source = {}
        for row in rows:
            assert len(row["content"]) == row["source_end"] - row["source_start"]
            for pos, char in enumerate(row["content"], row["source_start"]):
                assert source.setdefault(pos, char) == char

        def path(row):
            value = json.loads(row["heading_path"] or '{"version":1,"headings":[]}')
            assert value["version"] == 1
            valid = []
            for heading in value["headings"]:
                start, end = heading["span"]["start"], heading["span"]["end"]
                if "".join(source.get(pos, "\0") for pos in range(start, end)) == heading["text"]:
                    valid.append(heading)
                else:
                    stats["unverifiedHeadingReferences"] += 1
            return valid

        first_path = path(rows[0])
        root = first_path[0] if rows[0]["source_start"] == 0 and first_path and first_path[0]["level"] == 1 else None
        title = root["text"] if root else ""
        stats["documents"] += 1
        stats["documentsWithRootTitle"] += bool(title)
        stats["documentsWithGitPath"] += bool(docs[doc]["has_git_path"])
        complete = len(source) == max(source) + 1
        stats["documentsWithFullTextHashMatch"] += complete and hashlib.sha256(
            "".join(source[pos] for pos in range(len(source))).encode()).hexdigest() == docs[doc]["content_hash"]
        observed = {h["span"]["start"] for row in rows for h in path(row)}
        for row in rows:
            headings = path(row)
            parts = list(dict.fromkeys(h["text"] for h in headings if h != root and h["text"] != title))
            stats["chunks"] += 1
            stats["chunksWithPath"] += bool(headings)
            stats["chunksWithRootTitle"] += bool(title)
            stats["chunksWithSection"] += bool(parts)
            stats["chunksWithObservedInteriorHeading"] += any(
                row["source_start"] < start < row["source_end"]
                and all(h["span"]["start"] != start for h in headings) for start in observed)
            fields[str(row["id"])] = (title, "\n".join(parts))
    return fields, dict(stats)


def build(name, arm, original_mapping, universe, fields):
    mapping = json.loads(json.dumps(original_mapping))
    properties = mapping["properties"]
    if arm == "B":
        properties["retrieval_text"] = dict(properties["content"])
        properties["content"] = {"type": "text", "index": False}
        mapping["_source"] = {"excludes": ["retrieval_text"]}
    elif arm == "C":
        for field in ("document_title", "section_path"):
            properties[field] = dict(properties["content"])
        mapping["_source"] = {"excludes": ["document_title", "section_path"]}
    es(name, dict(settings={"number_of_shards": 1, "number_of_replicas": 0}, mappings=mapping), "PUT")
    lines = []
    for chunk, source in universe.items():
        assert source["chunk_id"] == chunk
        doc = dict(source)
        title, section = fields.get(chunk, ("", ""))
        if arm == "B":
            doc["retrieval_text"] = "\n".join(p for p in (title, section, doc["content"]) if p)
        elif arm == "C":
            if title:
                doc["document_title"] = title
            if section:
                doc["section_path"] = section
        lines.extend((json.dumps({"create": {"_id": chunk}}), json.dumps(doc, ensure_ascii=False)))
    result = es(name + "/_bulk?refresh=true", ("\n".join(lines) + "\n").encode(), "POST")
    assert not result["errors"]
    assert es(name + "/_count")["count"] == len(universe)


def hit_pairs(response):
    assert not response["timed_out"] and not response["_shards"]["failed"]
    return [(str(hit["sort"][1]), hit["_score"]) for hit in response["hits"]["hits"]]


def main():
    paths = ["p3-ret-06b/protocol.json", "p3-ret-06b/results.json", "p3-baseline-01a/gold.json",
             "p3-baseline-01a/published-snapshot.json", "p3-ret-05/gold.json", "p3-ret-05/published-snapshots.json"]
    protocol_path = OUT / "protocol.json"
    protocol = load(protocol_path)
    hashes = {p: hashlib.sha256((Path("evaluation") / p).read_bytes()).hexdigest() for p in paths}
    if "inputSha256" in protocol:
        assert protocol["inputSha256"] == hashes
    else:
        protocol["inputSha256"] = hashes
        save(protocol_path, protocol)

    old = {q["questionId"]: q for q in load("evaluation/p3-ret-06b/results.json")}
    mysql = load("evaluation/p3-baseline-01a/gold.json")
    cross = load("evaluation/p3-ret-05/gold.json")
    kb = mysql["knowledgeBaseId"]
    published = {key: (value["snapshotHash"], sorted((d["id"], d["active_version_id"])
                 for d in value["documents"])) for key, value in
                 load("evaluation/p3-ret-05/published-snapshots.json").items()}
    mysql_snapshot = load("evaluation/p3-baseline-01a/published-snapshot.json")
    published[kb] = mysql_snapshot["snapshotHash"], sorted(
        (int(d["documentId"]), int(d["indexVersionId"])) for d in mysql_snapshot["documents"])
    docs = {d["id"]: d for d in replay.pg(
        "SELECT d.id, d.knowledge_base_id, d.active_version_id, d.filename, d.content_hash, "
        "EXISTS (SELECT 1 FROM document_git_source g WHERE g.document_id=d.id) AS has_git_path "
        "FROM document d JOIN document_index_version v ON v.id=d.active_version_id AND v.document_id=d.id "
        "WHERE d.deleted_at IS NULL AND v.status='PUBLISHED'")}
    for key, (digest, expected) in published.items():
        actual = sorted((d["id"], d["active_version_id"]) for d in docs.values()
                        if str(d["knowledge_base_id"]) == key)
        assert actual == expected
        values = [int(key), len(actual)] + [x for pair in actual for x in pair]
        assert hashlib.sha256(struct.pack(">" + "q" * len(values), *values)).hexdigest() == digest

    raw_search = es(PROD + "/_search", {"size": 1000, "track_total_hits": True}, "POST")
    assert raw_search["hits"]["total"]["value"] == len(raw_search["hits"]["hits"])
    universe = {h["_source"]["chunk_id"]: h["_source"] for h in raw_search["hits"]["hits"]}
    sql_ids = ",".join(str(int(c)) for c in universe)
    chunks = {str(c["id"]): c for c in replay.pg(
        "SELECT id, document_id, index_version_id, knowledge_base_id, source_start, source_end, "
        f"chunk_order, heading_path, content FROM document_chunk WHERE id IN ({sql_ids})")}
    assert chunks.keys() == universe.keys()
    for chunk, source in universe.items():
        row = chunks[chunk]
        assert row["content"] == source["content"] and row["chunk_order"] == source["chunk_order"]
        assert all(str(row[field]) == source[field] for field in ("knowledge_base_id", "document_id", "index_version_id"))
    active = {c: row for c, row in chunks.items() if row["document_id"] in docs
              and row["index_version_id"] == docs[row["document_id"]]["active_version_id"]}
    fields, stats = metadata(active, docs)
    scope = {c: row for c, row in active.items() if str(row["knowledge_base_id"]) in published}
    _, scope_stats = metadata(scope, docs)
    mapping = es(PROD + "/_mapping")[PROD]["mappings"]
    settings = es(PROD + "/_settings")[PROD]["settings"]["index"]
    assert settings["number_of_shards"] == "1" and settings["number_of_replicas"] == "0"
    assert mapping["properties"]["content"] == {
        "type": "text", "analyzer": "ik_max_word", "search_analyzer": "ik_smart", "similarity": "BM25"}
    doc_ids = {d["path"]: int(d["documentId"]) for d in mysql["sources"]}
    queries = [dict(q, knowledgeBaseId=kb, evidence=[dict(e, documentId=doc_ids[e["path"]])
               for e in q["evidence"]]) for q in mysql["questions"]] + cross + protocol["newCases"]
    for q in queries:
        for span in q["evidence"]:
            if "chunkId" in span:
                chunk = scope[str(span["chunkId"])]
                assert str(chunk["knowledge_base_id"]) == q["knowledgeBaseId"]
                if "quote" in span:
                    assert chunk["content"] == span["quote"]

    suffix = uuid4().hex
    indices = {arm: "ka-ret06b2-" + suffix + "-" + arm.lower() for arm in "ABC"}
    created = []
    responses = {}
    raw = dict(indices=indices, mapping=mapping, productionSettings=settings, documents=docs, chunks=chunks,
               metadata=fields, queries=responses)
    RAW.mkdir(parents=True, exist_ok=True)
    try:
        created.append(indices["A"])
        build(indices["A"], "A", mapping, universe, fields)
        for q in queries:
            qid, key = q["questionId"], q["knowledgeBaseId"]
            versions = [str(v) for _, v in published[key][1]]
            production = lexical(q["query"], "A", key, versions)
            base = search(PROD, production)
            replica = search(indices["A"], production)
            assert hit_pairs(base) == hit_pairs(replica), qid
            if qid in old:
                expected = old[qid]["keywordRanks"]["OR"]
                assert [c for c, _ in hit_pairs(base)] == [r["id"] for r in expected], qid
            responses[qid] = dict(production=base, A=replica)
        # 基线已复现全排名与分数，才构建候选索引。
        for arm in "BC":
            created.append(indices[arm])
            build(indices[arm], arm, mapping, universe, fields)
        measurements = {qid: {arm: [] for arm in "ABC"} for qid in responses}
        for round_num in range(4):
            for q in queries:
                qid, key = q["questionId"], q["knowledgeBaseId"]
                versions = [str(v) for _, v in published[key][1]]
                order = "ABC"[round_num % 3:] + "ABC"[:round_num % 3]
                for arm in order:
                    query = lexical(q["query"], arm, key, versions)
                    response = search(indices[arm], query, size=40)
                    hit_pairs(response)
                    if round_num:
                        measurements[qid][arm].append(response["took"])
                        responses[qid][arm] = response

        diagnostics = diagnostic_queries(indices, queries, published, responses, fields, chunks, universe)
        raw["diagnostics"] = diagnostics
        raw["tookSamples"] = measurements
        stats_by_arm = {}
        for arm, index in indices.items():
            response = es(index + "/_stats/store,docs,segments")["indices"][index]["primaries"]
            stats_by_arm[arm] = dict(storeBytes=response["store"]["size_in_bytes"],
                                     documents=response["docs"]["count"], segments=response["segments"]["count"])
        rows = score(queries, responses, chunks, old, protocol, published, measurements)
        save(OUT / "results.json", rows)
        save(OUT / "diagnostics.json", diagnostics)
        save(OUT / "summary.json", summarize(rows, protocol, stats_by_arm, stats, scope_stats))
    finally:
        save(RAW / (suffix + ".json"), raw)
        for index in reversed(created):
            assert index.startswith("ka-ret06b2-" + suffix + "-")
            es(index, method="DELETE")


def diagnostic_queries(indices, queries, published, responses, fields, chunks, universe):
    result = {}
    cases = {
        "P3-MYSQL-01": ["2127035324963270657", "2127035324942299138"],
        "P3-MYSQL-02": ["2127035324963270657", "2127035324971659266", "2127035324980047873",
                        "2127035426347986947", "2127035377488539650"],
        "P3-MYSQL-06": ["2127035324980047873"],
        "P3-MYSQL-09": ["2127035325034573825"],
        "SPRING-02": [],
        "P3-MYSQL-10": [],
        "JAVA-01": [],
        "B2-RABBIT-01": ["2121843970255732740"],
    }
    for q in queries:
        qid, key = q["questionId"], q["knowledgeBaseId"]
        if qid not in cases:
            continue
        versions = [str(v) for _, v in published[key][1]]
        ids = list(dict.fromkeys(cases[qid] + [
            c for arm in "ABC" for c, _ in hit_pairs(responses[qid][arm])[:1]]))
        result[qid] = {"arms": {}}
        for arm, index in indices.items():
            query = lexical(q["query"], arm, key, versions)
            full = hit_pairs(search(index, query))
            ranks = {chunk: rank for rank, (chunk, _) in enumerate(full, 1)}
            tokens = es(index + "/_analyze", {"analyzer": "ik_smart", "text": q["query"]}, "POST")
            explains = {}
            for chunk in ids:
                reply = es(index + "/_explain/" + chunk, {"query": query}, "POST")
                explains[chunk] = dict(matched=reply["matched"], rank=ranks.get(chunk),
                                       explanation=reply.get("explanation"),
                                       title=fields.get(chunk, ("", ""))[0],
                                       section=fields.get(chunk, ("", ""))[1],
                                       documentId=str(chunks[chunk]["document_id"]))
            body_terms = {}
            for chunk in cases[qid]:
                terms = es(index + "/_analyze",
                           {"analyzer": "ik_max_word", "text": universe[chunk]["content"]}, "POST")
                query_terms = {t["token"] for t in tokens["tokens"]}
                body_terms[chunk] = sorted({t["token"] for t in terms["tokens"]} & query_terms)
            result[qid]["arms"][arm] = dict(queryTerms=[t["token"] for t in tokens["tokens"]],
                                            contentTermMatches=body_terms, explains=explains)
    return result


def score(queries, responses, chunks, old, protocol, published, measurements):
    rows = []
    for q in queries:
        qid = q["questionId"]
        spans = q["evidence"]
        vector = old[qid]["runs"]["VECTOR"]["stages"]["vector"]["ids"] if qid in old else None
        arms = {}
        for arm in "ABC":
            pairs = hit_pairs(responses[qid][arm])[:40]
            ids = [c for c, _ in pairs]
            gold = replay.coverage(ids, spans, chunks)
            ranks = [rank for rank in gold["goldCompleteRanks"] if rank is not None]
            counts = {}
            for k in (5, 10, 20):
                bucket = Counter(str(chunks[c]["document_id"]) for c in ids[:k])
                counts[k] = dict(documents=len(bucket), maxShare=max(bucket.values(), default=0) / max(1, len(ids[:k])))
            item = dict(ranking=[dict(id=c, score=s, documentId=str(chunks[c]["document_id"]))
                                 for c, s in pairs],
                        totalHits=responses[qid][arm]["hits"]["total"]["value"],
                        goldCompleteRanks=gold["goldCompleteRanks"],
                        recall={k: replay.coverage(ids[:k], spans, chunks)["goldRecall"]
                                for k in protocol["controls"]["depths"]},
                        reciprocalRank=1 / min(ranks) if ranks else 0, concentration=counts,
                        tookMillis=measurements[qid][arm], hybrid=None)
            if vector is not None:
                fusion = replay.fusion(vector, ids[:20])
                final = fusion[:5]
                ctx, tokens = replay.context(final, chunks)
                item["hybrid"] = dict(estimatedTokens=tokens, budgetExcluded=len(final)-len(ctx),
                                      stages={name: dict(ids=group, **replay.coverage(group, spans, chunks))
                                              for name, group in dict(fusion=fusion, final=final, context=ctx).items()})
                if arm == "A":
                    for name, stage in item["hybrid"]["stages"].items():
                        assert stage["ids"] == old[qid]["runs"]["OR_RRF"]["stages"][name]["ids"], (qid, name)
            arms[arm] = item
        rows.append(dict(questionId=qid, query=q["query"], exactTerm=qid in protocol["exactTerms"],
                         group="tuning" if qid in protocol["tuning"] else ("new" if vector is None else "heldOut"),
                         snapshotHash=published[q["knowledgeBaseId"]][0],
                         gold=[dict(e, chunkId=str(e["chunkId"])) if "chunkId" in e else e for e in spans],
                         arms=arms))
    return rows


def summarize(rows, protocol, storage, metadata_all, metadata_scope):
    groups = dict(all=rows, tuning=[r for r in rows if r["group"] == "tuning"],
                  heldOut=[r for r in rows if r["group"] != "tuning"],
                  new=[r for r in rows if r["group"] == "new"], exact=[r for r in rows if r["exactTerm"]],
                  cross=[r for r in rows if r["questionId"].startswith(("SPRING-", "JAVA-", "REDIS-"))])
    summary = {}
    for name, group in groups.items():
        summary[name] = {}
        for arm in "ABC":
            runs = [r["arms"][arm] for r in group]
            past = [run["hybrid"] for run in runs if run["hybrid"] is not None]
            summary[name][arm] = dict(
                count=len(runs), recall={k: mean(run["recall"][k] for run in runs)
                                         for k in protocol["controls"]["depths"]},
                mrr=mean(run["reciprocalRank"] for run in runs),
                meanTop10MaxDocumentShare=mean(run["concentration"][10]["maxShare"] for run in runs),
                medianTookMillis=median(t for run in runs for t in run["tookMillis"]),
                hybridRecall={phase: mean(run["stages"][phase]["goldRecall"] for run in past)
                              for phase in ("fusion", "final", "context")} if past else None)
    return dict(productionBaselineExactMatches=len(rows), metadataAll=metadata_all, metadataScope=metadata_scope,
                storage=storage, groups=summary)


if __name__ == "__main__":
    main()
