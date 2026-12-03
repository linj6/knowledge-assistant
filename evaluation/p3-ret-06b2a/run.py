import base64
import hashlib
import importlib.util
import json
import subprocess
import sys
from collections import Counter, defaultdict
from pathlib import Path
from uuid import uuid4

OUT = Path("evaluation/p3-ret-06b2a")
RAW = Path(".local/evaluation/p3-ret-06b2a")
B2 = Path("evaluation/p3-ret-06b2")
ARCHIVE = Path(".local/evaluation/p3-ret-06b2/b64a5573e60f40ff808823b5f5728aba.json")
spec = importlib.util.spec_from_file_location("ret06b2", B2 / "run.py")
experiment = importlib.util.module_from_spec(spec)
spec.loader.exec_module(experiment)
load, save, es = experiment.load, experiment.save, experiment.es


def parse_documents(raw, classpath):
    grouped = defaultdict(list)
    for chunk in raw["chunks"].values():
        grouped[str(chunk["document_id"])].append(chunk)

    inputs = RAW / "source"
    inputs.mkdir(exist_ok=True)
    documents = {}
    files = []
    for doc, chunks in grouped.items():
        info = raw["documents"][doc]
        assert all(chunk["index_version_id"] == info["active_version_id"] for chunk in chunks)
        source = [""] * max(c["source_end"] for c in chunks)
        for c in chunks:
            start, end = c["source_start"], c["source_end"]
            assert len(c["content"]) == end - start
            for i, char in enumerate(c["content"], start):
                assert not source[i] or source[i] == char
                source[i] = char
        assert all(source)
        text = "".join(source)
        content = text.encode()
        assert hashlib.sha256(content).hexdigest() == info["content_hash"]
        file = inputs / (doc + Path(info["filename"]).suffix)
        file.write_bytes(content)
        files.append(str(file))
        documents[doc] = (text, chunks)

    output = subprocess.check_output(
        ["java", "-cp", classpath, str(OUT / "ParseSections.java"), *files], text=True, encoding="utf8")
    fragments = defaultdict(list)
    for line in output.splitlines():
        name, start, end, *headings = line.split("\t")
        path = []
        for heading in headings:
            level, left, right, text = heading.split(":", 3)
            path.append((int(level), int(left), int(right), base64.b64decode(text).decode()))
        fragments[Path(name).stem].append((int(start), int(end), tuple(path)))
    assert fragments.keys() == documents.keys()
    return documents, fragments


def analyze(raw, documents, fragments, evaluated_libraries):
    candidates = {}
    audit = []
    for doc, (source, chunks) in documents.items():
        doc_fragments = fragments[doc]
        for chunk in chunks:
            cid = str(chunk["id"])
            start, end = chunk["source_start"], chunk["source_end"]
            stored = json.loads(chunk["heading_path"] or '{"headings":[]}')["headings"]
            original = tuple((h["level"], h["span"]["start"], h["span"]["end"], h["text"]) for h in stored)
            parsed_start = next(path for left, right, path in doc_fragments if left <= start < right)
            counts = Counter()
            for left, right, path in doc_fragments:
                if left < end and right > start:
                    weight = sum(not c.isspace() for c in source[max(left, start):min(right, end)])
                    if weight:
                        counts[path] += weight
            title, section = raw["metadata"][cid]
            chosen = parsed_start
            if counts:
                path, count = counts.most_common(1)[0]
                if count * 2 > counts.total():
                    chosen = path
            if parsed_start != original:
                # 保留来源不一致的历史数据，避免把解析差异混入候选。
                chosen = original
            new_section = "\n".join(dict.fromkeys(h[3] for h in chosen if h[3] != title))
            if chosen == original:
                new_section = section
            candidates[cid] = (title, new_section)
            audit.append(dict(chunkId=cid, documentId=doc, evaluatedLibrary=str(chunk["knowledge_base_id"]) in evaluated_libraries,
                              crossSection=len([p for p in counts if p]) > 1,
                              uncoveredPrefix=() in counts and any(counts.keys()),
                              matchesStart=parsed_start == original, start=section, dominant=new_section,
                              title=title,
                              paths=[dict(path=[h[3] for h in p], nonWhitespaceCodePoints=n)
                                     for p, n in counts.items()]))
    return candidates, audit


def ranked(index, query):
    return experiment.hit_pairs(experiment.search(index, query))


def metrics(ids, gold, chunks, vector):
    result = dict(recall={k: experiment.replay.coverage(ids[:k], gold, chunks)["goldRecall"]
                          for k in (5, 10, 20, 40)})
    ranks = experiment.replay.coverage(ids[:40], gold, chunks)["goldCompleteRanks"]
    result["goldCompleteRanksAt40"] = ranks
    result["mrrAt40"] = max((1 / r for r in ranks if r), default=0)
    if vector is not None:
        fused = experiment.replay.fusion(vector, ids[:20])
        final = fused[:5]
        ctx, tokens = experiment.replay.context(final, chunks)
        result["hybrid"] = dict(budgetExcluded=len(final) - len(ctx), tokens=tokens,
                                stages={phase: dict(ids=items, **experiment.replay.coverage(items, gold, chunks))
                                        for phase, items in dict(fusion=fused, final=final, context=ctx).items()})
    return result


def targeted(index, query, q, ranks, raw, audit):
    ids = {cid for cid, _ in ranks[:5]}
    gold_by_id = defaultdict(list)
    for gold in q["gold"]:
        for cid, c in raw["chunks"].items():
            if (str(c["document_id"]) == str(gold["documentId"])
                    and c["source_start"] < gold["sourceEnd"] and c["source_end"] > gold["sourceStart"]):
                ids.add(cid)
                gold_by_id[cid].append(dict(
                    evidenceId=gold["evidenceId"],
                    complete=c["source_start"] <= gold["sourceStart"] and c["source_end"] >= gold["sourceEnd"]))
    if q["questionId"] == "P3-MYSQL-02":
        ids.update(("2127035324963270657", "2127035426347986947"))
    order = {cid: (rank, score) for rank, (cid, score) in enumerate(ranks, 1)}
    analysis = es(index + "/_analyze", {"analyzer": "ik_smart", "text": q["query"]}, "POST")
    query_terms = {t["token"] for t in analysis["tokens"]}
    details = {}
    for cid in sorted(ids):
        profile = audit[cid]
        reply = es(index + "/_explain/" + cid, {"query": query}, "POST")

        def fields(node):
            for child in node.get("details", []):
                if child["description"].startswith("weight("):
                    yield dict(score=child["value"], weight=child["description"])
                else:
                    yield from fields(child)

        body = raw["chunks"][cid]["content"]
        tokens = es(index + "/_analyze", {"analyzer": "ik_max_word", "text": body}, "POST")
        details[cid] = dict(
            rank=order.get(cid), goldOverlaps=gold_by_id[cid], sectionStart=profile["start"],
            sectionDominant=profile["dominant"], title=profile["title"],
            bodyTermMatches=sorted(query_terms & {t["token"] for t in tokens["tokens"]}),
            contributions=list(fields(reply.get("explanation") or {})), explanation=reply.get("explanation"))
    return dict(queryTerms=sorted(query_terms), details=details)


def main(classpath):
    RAW.mkdir(parents=True, exist_ok=True)
    raw = load(ARCHIVE)
    baseline = load(B2 / "results.json")
    frozen_hashes = {str(path): hashlib.sha256(path.read_bytes()).hexdigest() for path in
                     (ARCHIVE, B2 / "results.json", B2 / "protocol.json",
                      Path("evaluation/p3-ret-06b/results.json"))}
    protocol = dict(inputSha256=frozen_hashes, base="RET-06B2 C",
                    candidate="重解析原文。只有非空白码点严格过半落在同一解析路径时采用该路径。其他情况沿用起点路径。保留原文、根标题和各字段权重。",
                    crossSection="块内至少两个不同的非空解析路径各有非空白码点；未分节前缀另计。",
                    scope="冻结19题、同单分片全部218块；原16题复算固定RRF。")
    protocol_path = OUT / "protocol.json"
    if protocol_path.exists():
        assert load(protocol_path) == protocol
    else:
        save(protocol_path, protocol)
    archive = {q["questionId"]: q for q in load("evaluation/p3-ret-06b/results.json")}
    published = defaultdict(list)
    for doc in raw["documents"].values():
        published[str(doc["knowledge_base_id"])].append(str(doc["active_version_id"]))
    libraries = {r["knowledgeBaseId"] for r in load("evaluation/p3-ret-05/gold.json")}
    libraries.add(load("evaluation/p3-baseline-01a/gold.json")["knowledgeBaseId"])
    documents, fragments = parse_documents(raw, classpath)
    changed, audit = analyze(raw, documents, fragments, libraries)
    audit_by_id = {r["chunkId"]: r for r in audit}
    save(OUT / "metadata.json", audit)
    assert any(r["start"] != r["dominant"] for r in audit)

    production = es(experiment.PROD + "/_search", {"size": 1000, "track_total_hits": True}, "POST")
    universe = {h["_source"]["chunk_id"]: h["_source"] for h in production["hits"]["hits"]}
    assert universe.keys() == raw["chunks"].keys()
    for cid, doc in universe.items():
        source = raw["chunks"][cid]
        assert doc["content"] == source["content"] and doc["chunk_order"] == source["chunk_order"]
        assert all(doc[field] == str(source[field]) for field in ("document_id", "index_version_id", "knowledge_base_id"))
    assert es(experiment.PROD + "/_mapping")[experiment.PROD]["mappings"] == raw["mapping"]
    suffix = uuid4().hex
    names = {arm: f"ka-ret06b2a-{suffix}-{arm.lower()}" for arm in ("C", "D")}
    created = []
    details, results = {}, []
    try:
        for arm, fields in (("C", raw["metadata"]), ("D", changed)):
            name = names[arm]
            created.append(name)
            experiment.build(name, "C", raw["mapping"], universe, fields)
        for q in baseline:
            qid = q["questionId"]
            original = archive.get(qid)
            if original:
                first = original["runs"]["VECTOR"]["stages"]["vector"]["ids"][0]
                kb = str(raw["chunks"][first]["knowledge_base_id"])
                vector = original["runs"]["VECTOR"]["stages"]["vector"]["ids"]
            else:
                kb = str(raw["chunks"][str(q["gold"][0]["chunkId"])]["knowledge_base_id"])
                vector = None
            expected = sorted(int(v) for v in published[kb])
            actual = experiment.replay.pg(
                "SELECT d.active_version_id FROM document d JOIN document_index_version v ON v.id=d.active_version_id "
                f"WHERE d.knowledge_base_id={int(kb)} AND d.deleted_at IS NULL AND v.status='PUBLISHED'")
            assert sorted(row["active_version_id"] for row in actual) == expected
            query = experiment.lexical(q["query"], "C", kb, published[kb])
            arms = {}
            if qid in ("P3-MYSQL-02", "P3-MYSQL-10"):
                production_query = experiment.lexical(q["query"], "A", kb, published[kb])
                production_ranks = ranked(experiment.PROD, production_query)
                assert production_ranks[:40] == [(r["id"], r["score"]) for r in q["arms"]["A"]["ranking"]]
                details[qid] = {"A": targeted(experiment.PROD, production_query, q, production_ranks,
                                               raw, audit_by_id)}
            for arm, index in names.items():
                hits = ranked(index, query)
                if arm == "C":
                    assert hits[:40] == [(r["id"], r["score"]) for r in q["arms"]["C"]["ranking"]], qid
                ids = [cid for cid, _ in hits]
                arms[arm] = dict(ranking=[dict(id=cid, score=s) for cid, s in hits[:40]],
                                 **metrics(ids, q["gold"], raw["chunks"], vector))
                if qid in ("P3-MYSQL-02", "P3-MYSQL-10"):
                    details.setdefault(qid, {})[arm] = targeted(index, query, q, hits, raw, audit_by_id)
            results.append(dict(questionId=qid, group=q["group"], exactTerm=q["exactTerm"], arms=arms))
        save(OUT / "results.json", results)
        save(RAW / (suffix + "-explain.json"), details)
        for q in details.values():
            for arm in q.values():
                for item in arm["details"].values():
                    item.pop("explanation")
        save(OUT / "explain-summary.json", details)
    finally:
        for index in reversed(created):
            es(index, method="DELETE")


if __name__ == "__main__":
    main(sys.argv[1])
