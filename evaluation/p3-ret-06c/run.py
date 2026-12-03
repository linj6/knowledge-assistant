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

OUT = Path("evaluation/p3-ret-06c")
RAW = Path(".local") / OUT
B3 = OUT.with_name("p3-ret-06b3")
B2 = OUT.with_name("p3-ret-06b2")
spec = importlib.util.spec_from_file_location("b3", B3 / "replay.py")
b3 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b3)
load, save = b3.load, b3.save
CASES = {
    "P3-MYSQL-01": "tuning",
    "P3-MYSQL-02": "tuning",
    "P3-MYSQL-10": "prior-fusion-validation",
    "SPRING-02": "prior-fusion-validation",
    "B2-MYSQL-01": "independent-broad",
    "B2-RABBIT-01": "independent-exact",
}
HOST = "dashscope.aliyuncs.com"


def freeze():
    prior = load(B3 / "protocol.json")["inputs"]
    paths = [B3 / "results.json", B2 / "results.json", B2 / "protocol.json",
             OUT / "run.py", OUT / "Prepare.java", OUT / "rules.md",
             Path("src/main/resources/prompts/rag-answer-v1.txt")]
    hashes = {str(p): hashlib.sha256(Path(p).read_bytes()).hexdigest()
              for p in [*prior, *paths]}
    assert all(hashes[p] == expected for p, expected in prior.items())
    raw = load(b3.RAW)
    rows = {row["questionId"]: row for row in load(B2 / "results.json")}
    cases = {}
    for qid, group in CASES.items():
        row = rows[qid]
        gold = row["gold"][0]
        seed = gold.get("chunkId") or row["arms"]["A"]["ranking"][0]["id"]
        kb = raw["chunks"][str(seed)]["knowledge_base_id"]
        pairs = sorted((d["id"], d["active_version_id"]) for d in raw["published"]
                       if d["knowledge_base_id"] == kb)
        values = [kb, len(pairs), *(n for pair in pairs for n in pair)]
        assert hashlib.sha256(struct.pack(">" + "q" * len(values), *values)).hexdigest() == row["snapshotHash"]
        cases[qid] = dict(group=group, query=row["query"], gold=row["gold"],
                          snapshotHash=row["snapshotHash"], kb=kb, published=pairs)
    protocol = dict(cases=cases, inputs=hashes, arms={"A": "content BM25", "C": "multi-field BM25"},
                    rrfK=60, routeDepth=20, fusionTop=20, finalTop=5, evidenceTokens=4000,
                    evidenceUtf16=16000, history=[], memory=[], rewrite=False, rerank=False,
                    chatModel="qwen-plus", embeddingModel="text-embedding-v4",
                    embeddingDimensions=1024, host=HOST, temperature=0.1, thinking=False,
                    requestBudget=12000, maxOutput=1024, maxCalls=dict(chat=12, embedding=2, rerank=0, rewrite=0),
                    cnyPerMillion=dict(chatInput=0.8, chatOutput=2, embedding=0.5),
                    planningEstimateCny=round((12*12000*0.8 + 12*1024*2 + 2*256*0.5)/1e6, 6))
    path = OUT / "protocol.json"
    if path.exists():
        assert load(path) == json.loads(json.dumps(protocol))
    else:
        save(path, protocol)
    return cases, rows, raw["chunks"]


def sql(query):
    command = 'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At'
    result = subprocess.run(["docker", "exec", "-i", "knowledge-assistant-postgres-1", "sh", "-c", command],
                            input=("SET default_transaction_read_only=on;\n" + query).encode(),
                            capture_output=True, check=True)
    return json.loads(result.stdout.splitlines()[-1])


def verify_snapshot(case, chunks):
    kb = case["kb"]
    pairs = sql(f"""SELECT jsonb_agg(ARRAY[d.id,d.active_version_id] ORDER BY d.id)
        FROM document d JOIN document_index_version v ON v.id=d.active_version_id AND v.document_id=d.id
        WHERE d.knowledge_base_id={kb} AND v.status='PUBLISHED';""")
    assert pairs == [list(pair) for pair in case["published"]]
    rows = sql(f"""SELECT jsonb_agg(json_build_object('id', c.id::text, 'hash', md5(c.content),
              'start', c.source_start, 'end', c.source_end, 'document', c.document_id,
              'version', c.index_version_id, 'heading', c.heading_path, 'embedded', c.embedding IS NOT NULL))
        FROM document_chunk c JOIN document d ON d.id=c.document_id
          AND d.active_version_id=c.index_version_id
        WHERE c.knowledge_base_id={kb};""")
    assert {r["id"] for r in rows} == {cid for cid, c in chunks.items() if c["knowledge_base_id"] == kb}
    for row in rows:
        c = chunks[row["id"]]
        assert row["hash"] == hashlib.md5(c["content"].encode()).hexdigest()
        assert (row["start"], row["end"], row["document"], row["version"], row["heading"]) == (
            c["source_start"], c["source_end"], c["document_id"], c["index_version_id"], c["heading_path"])
        assert row["embedded"]


def invoke(name, kind, body, online):
    request, response, meta = (RAW / f"{name}.{suffix}.json" for suffix in ("request", "response", "meta"))
    if not request.exists():
        assert online
        expected = ("qwen-plus", "text-embedding-v4", "https://" + HOST + "/compatible-mode/v1")
        config = Path("config/application-local.yml").read_text(encoding="utf-8-sig")
        settings = dict(re.findall(r"^    ([\w-]+):\s*(.+)$", config.split("  rerank:")[0], re.M))
        assert tuple(settings[k].strip().strip("'\042") for k in ("chat-model", "embedding-model", "base-url")) == expected
        key = settings["api-key"].strip().strip("'\042")
        assert key.startswith("sk-")
        pattern = "B2-*.embedding.request.json" if kind == "embeddings" else "*.chat.request.json"
        assert len(list(RAW.glob(pattern))) < (2 if kind == "embeddings" else 12)
        with request.open("xb") as file:
            file.write(json.dumps(body, ensure_ascii=False).encode())
        start = time.monotonic()
        conn = http.client.HTTPSConnection(HOST, timeout=60)
        try:
            conn.request("POST", "/compatible-mode/v1/" + kind, request.read_bytes(),
                         {"Content-Type": "application/json", "Authorization": "Bearer " + key})
            reply = conn.getresponse()
            response.write_bytes(reply.read())
            save(meta, dict(status=reply.status, elapsedMs=round((time.monotonic()-start)*1000)))
        finally:
            conn.close()
    assert load(request) == body and load(meta)["status"] == 200, name
    return load(response)


def get_vector(qid, case, online):
    archive = RAW / (qid + ".vector.json")
    reply = invoke(qid + ".embedding", "embeddings", dict(model="text-embedding-v4",
                   input=case["query"], dimensions=1024, encoding_format="float"), online)
    vector = reply["data"][0]["embedding"]
    assert len(vector) == 1024 and all(math.isfinite(x) for x in vector)
    if not archive.exists():
        pairs = ",".join(f"({doc},{ver})" for doc, ver in case["published"])
        ranking = sql(f"""SELECT jsonb_agg(row_to_json(r) ORDER BY r.distance,r.id::bigint) FROM (
          SELECT c.id::text, c.embedding <=> '{json.dumps(vector)}'::vector AS distance
          FROM document_chunk c JOIN document d ON d.id=c.document_id
            AND d.knowledge_base_id=c.knowledge_base_id AND d.active_version_id=c.index_version_id
          JOIN document_index_version v ON v.id=c.index_version_id AND v.document_id=d.id
          WHERE c.knowledge_base_id={case["kb"]} AND v.status='PUBLISHED'
            AND (c.document_id,c.index_version_id) IN ({pairs}) AND c.embedding IS NOT NULL
          ORDER BY distance,c.id LIMIT 20) r;""")
        save(archive, dict(ranking=ranking, snapshotHash=case["snapshotHash"]))
    frozen = load(archive)
    assert frozen["snapshotHash"] == case["snapshotHash"]
    return [r["id"] for r in frozen["ranking"]]


def prepare(qid, case, final, chunks, classpath):
    fields = dict(id="chunkId", knowledge_base_id="knowledgeBaseId", document_id="documentId",
                  index_version_id="indexVersionId", source_start="sourceStart", source_end="sourceEnd",
                  heading_path="headingPath", content="content")
    data = dict(question=case["query"], chunks=[
        dict({dest: chunks[cid][src] for src, dest in fields.items()}, finalRank=rank)
        for rank, cid in enumerate(final, 1)])
    result = subprocess.run(["java", "-cp", classpath, str(OUT / "Prepare.java")],
                            input=json.dumps(data, ensure_ascii=False).encode(),
                            stdout=subprocess.PIPE, check=True)
    return json.loads(result.stdout.decode())


def parse(reply, ids):
    def strict(pairs):
        node = dict(pairs)
        if len(node) != len(pairs):
            raise ValueError()
        return node

    choice = reply["choices"][0]
    try:
        raw = choice["message"]["content"]
        answer = json.loads(raw, object_pairs_hook=strict)
        assert choice["finish_reason"] == "stop" and len(raw.encode("utf-16-le")) <= 65536
        assert set(answer) == {"answerable", "answer", "citations"}
        assert type(answer["answerable"]) is bool and isinstance(answer["answer"], str) and answer["answer"].strip()
        citations = answer["citations"]
        assert isinstance(citations, list) and bool(citations) == answer["answerable"]
        assert all(isinstance(c, str) and c in ids for c in citations) and len(set(citations)) == len(citations)
        return dict(status="ANSWERED" if answer["answerable"] else "INSUFFICIENT_EVIDENCE", **answer)
    except (AssertionError, ValueError, TypeError, KeyError):
        return dict(status="OUTPUT_INVALID")


def main(mode):
    cases, rows, chunks = freeze()
    if mode == "freeze":
        return
    assert mode in ("run", "replay", "preflight")
    RAW.mkdir(parents=True, exist_ok=True)
    prior = {r["questionId"]: r for r in load(B3 / "results.json")["rows"]}
    report = next(Path("target/surefire-reports").glob("TEST-*.xml"))
    classpath = ET.parse(report).find(".//property[@name='java.class.path']").attrib["value"]
    for qid, case in cases.items():
        if qid not in prior and mode != "replay":
            verify_snapshot(case, chunks)
    results = {}
    requests = {}
    for qid, case in cases.items():
        if qid in prior:
            vector = prior[qid]["inputs"]["A"]["runs"]["RRF"]["stages"]["vector"]["ids"]
        elif mode == "preflight":
            continue
        else:
            vector = get_vector(qid, case, mode == "run")
        results[qid] = dict(vector=vector, arms={})
        for arm in ("A", "C"):
            bm25 = [r["id"] for r in rows[qid]["arms"][arm]["ranking"][:20]]
            assert all((chunks[c]["document_id"], chunks[c]["index_version_id"]) in case["published"]
                       and chunks[c]["knowledge_base_id"] == case["kb"] for c in vector + bm25)
            if qid in prior:
                assert vector == prior[qid]["inputs"][arm]["runs"]["RRF"]["stages"]["vector"]["ids"]
            fusion = [r["id"] for r in b3.rank(vector, bm25, (1, 1))[:20]]
            final = fusion[:5]
            context = prepare(qid, case, final, chunks, classpath)
            if qid in prior:
                old = prior[qid]["inputs"][arm]["runs"]["RRF"]["stages"]
                assert [fusion, final, context["ids"]] == [old[s]["ids"] for s in ("fusion", "final", "context")]
            ids = {f"E{i}": cid for i, cid in enumerate(context["ids"], 1)}
            requests[qid, arm] = dict(model="qwen-plus", messages=context["messages"],
                                      temperature=0.1, max_tokens=1024, enable_thinking=False)
            results[qid]["arms"][arm] = dict(bm25=bm25, fusion=fusion, final=final, evidence=ids,
                tokens=context["tokens"], excluded=[c for c in final if c not in context["ids"]],
                coverage={stage: b3.original.coverage(items, case["gold"], chunks)
                          for stage, items in dict(fusion=fusion, final=final, context=context["ids"]).items()})
    if mode == "preflight":
        print("Preflight OK: 2 snapshots and 8 archived contexts")
        return
    for (qid, arm), body in requests.items():
        result = results[qid]["arms"][arm]
        reply = invoke(f"{qid}-{arm}.chat", "chat/completions", body, mode == "run")
        result.update(output=parse(reply, result["evidence"]), usage=reply["usage"], model=reply["model"],
                      http=load(RAW / f"{qid}-{arm}.chat.meta.json"))
        print(qid, arm, result["output"]["status"], flush=True)
    save(OUT / "results.json", results)


if __name__ == "__main__":
    main(sys.argv[1])

