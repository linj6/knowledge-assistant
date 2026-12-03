import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RAW = ROOT.parent.parent / ".local/evaluation/p3-ret-05"

def load(path):
    return json.loads(path.read_text(encoding="utf-8"))

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def collect():
    gold = load(ROOT / "gold.json")
    runs = []
    system_prompt = None
    for q in gold:
        pair = []
        for group, strategy in (("A", "HYBRID_RRF"), ("B", "VECTOR")):
            stem = q["questionId"] + "-" + group
            path = RAW / (stem + ".json")
            raw = load(path)
            run, accounting = raw["execution"], raw["modelAccounting"]
            trace, answer = run["trace"], run["answer"]
            assert trace["retrieval"]["diagnostics"]["snapshotHash"] == q["snapshotHash"]
            assert answer["actualStrategy"] == strategy and not answer["degraded"]
            assert accounting["embeddingCalls"] == int(group == "A") and accounting["rerankCalls"] == 0
            assert accounting["chatCalls"] == len(trace["modelCalls"]) <= 1
            context = run["context"]["selectedEvidence"]
            model = next(iter(trace["modelCalls"]), None)
            elapsed = trace["stages"]["OVERALL"]["elapsedMillis"]
            if model:
                system, user = model["messages"]
                assert model["model"] == "qwen-plus" and model["promptVersion"] == "rag-answer-v1"
                assert model["requestBudget"] == 12000 and model["outputReserve"] == 1024
                assert model["estimatedInputTokens"] + model["outputReserve"] <= model["requestBudget"]
                assert not trace["captureFailures"] and model["finishReason"] == "STOP"
                assert not system["content"]["truncated"] and not user["content"]["truncated"]
                system_prompt = system_prompt or system["content"]["value"]
                assert system_prompt == system["content"]["value"]
                sent = json.loads(user["content"]["value"])
                assert sent["question"] == q["query"] and not sent.get("history") and not sent.get("memory")
                assert sent["evidence"] == [
                    {key: e[key] for key in ("evidenceId", "headingPath", "content")} for e in context
                ]
            pair.append(dict(questionId=q["questionId"], group=group, snapshotHash=q["snapshotHash"],
                answer=answer, scores=load(RAW / (stem + ".scores.json")),
                retrieval=trace["retrieval"]["diagnostics"], context=context, elapsedMillis=elapsed,
                model={key: value for key, value in model.items() if key not in ("messages", "responses")} if model else None,
                accounting={key: value for key, value in accounting.items() if key != "queryVector"},
                rawSha256=digest(path)))
        assert load(RAW / (q["questionId"]+"-A.json"))["modelAccounting"]["queryVector"] == load(
            RAW / (q["questionId"]+"-B.json"))["modelAccounting"]["queryVector"]
        runs.extend(pair)
    assert len(runs) == 12
    assert sum(r["accounting"]["chatCalls"] for r in runs) == 12
    assert sum(r["accounting"]["embeddingCalls"] for r in runs) == 6
    result = dict(runId="ret05-20261201-local", codeSha="1d5671077faaf8f477ff3eefb34db3ca36d77242",
        goldSha256=digest(ROOT / "gold.json"), snapshotsSha256=digest(ROOT / "published-snapshots.json"),
        systemPromptSha256=hashlib.sha256(system_prompt.encode("utf-8")).hexdigest(),
        configuration=raw["effectiveConfiguration"], runs=runs)
    (ROOT / "results.json").write_text(json.dumps(result, ensure_ascii=False, indent=2)+"\n",
        encoding="utf-8", newline="\n")

if __name__ == "__main__":
    collect()
