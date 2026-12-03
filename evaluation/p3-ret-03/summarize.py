"""离线归档真实回答及逐题审核草案。"""
import hashlib
import json
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
RAW = ROOT / ".local/evaluation/p3-ret-03"


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def model_evidence(call):
    assert len(call["messages"]) == 2
    assert not any(message["content"]["truncated"] for message in call["messages"])
    user = json.loads(call["messages"][1]["content"]["value"])
    assert set(user) == {"question", "evidence"}
    return user["evidence"]


def accounting(input_tokens, output_tokens, elapsed):
    return dict(
        inputTokens=input_tokens,
        outputTokens=output_tokens,
        chatMs=elapsed,
        nonThinkingEstimatedCny=round((input_tokens * 0.8 + output_tokens * 2) / 1e6, 8),
        thinkingEstimatedCny=round((input_tokens * 0.8 + output_tokens * 8) / 1e6, 8),
    )


def collect():
    base = read(HERE.parent / "p3-baseline-01b/results.json")
    reviews = read(HERE / "review-draft.json") if (HERE / "review-draft.json").exists() else {}
    questions = []
    for q in base["questions"]:
        qid = q["questionId"]
        archive = ROOT / ".local/evaluation/p3-baseline-01b" / (qid + ".json")
        assert digest(archive) == q["archiveSha256"]
        call = next(c for c in read(archive)["execution"]["trace"]["modelCalls"] if c["phase"] == "GENERATION")
        usage = q["modelUsage"]
        variants = {
            "A": dict(
                answer=q["answer"],
                status=q["status"],
                citations=q["citations"],
                citationIdentityChecked=q["citationIdentityChecked"],
                evidence=model_evidence(call),
                contextIds=q["candidateIds"]["CONTEXT"],
                gold=q["automaticCoverage"]["CONTEXT"],
                model=call["model"],
                usage=accounting(usage["chatInputTokens"], usage["chatOutputTokens"], usage["chatMs"]),
                archiveSha256=q["archiveSha256"],
                baselineReviewDraft=q["aiReviewDraft"],
            )
        }
        facts = [f["fact"] for f in q["aiReviewDraft"]["facts"]]
        for name in "BC":
            path = RAW / f"{qid}-{name}.json"
            if not path.exists():
                continue
            r = read(path)
            assert r["citationValidated"] and r["variant"] == name
            call, generation, row = r["request"], r["generation"], r["assembly"]
            assert row["questionId"] == qid
            assert [f["fact"] for f in row["semanticDraft"]["facts"]] == facts
            usage = generation["usage"]
            variants[name] = dict(
                answer=r["answer"]["answer"],
                status="ANSWERED" if r["answer"]["answerable"] else "INSUFFICIENT_EVIDENCE",
                citations=r["citations"],
                citationIdentityChecked=True,
                evidence=model_evidence(call),
                contextIds=row["contextIds"],
                finalIds=row["finalIds"],
                gold=row["gold"],
                ret02EvidenceDraft=row["semanticDraft"],
                model=generation["modelId"],
                finishReason=generation["finishReason"],
                estimatedInputTokens=call["estimatedInputTokens"],
                usage=accounting(usage["inputTokens"], usage["outputTokens"], call["elapsedMillis"]),
                archiveSha256=digest(path),
            )
        for name, variant in variants.items():
            if qid in reviews:
                draft = reviews[qid][name]
                assert len(draft["answerFacts"]) == len(draft["evidenceFacts"]) == len(facts)
                assert set(draft["answerFacts"] + draft["evidenceFacts"]) <= set("CPM")
                variant["reviewDraft"] = draft
        questions.append(dict(questionId=qid, query=q["query"], facts=facts, variants=variants))
    return dict(
        snapshotHash=base["snapshotHash"],
        goldSha256=base["goldSha256"],
        ret02Commit="1c0b8cc",
        baselineCommit="8192d09",
        reviewStatus="PENDING_INDEPENDENT_HUMAN_REVIEW",
        independentHumanReviewCount=0,
        configurations={
            "A": dict(strategy="HYBRID_RRF", rrfK=60, finalTopK=5, evidenceBudget=4000),
            "B": dict(strategy="VECTOR", finalTopK=5, evidenceBudget=4000),
            "C": dict(strategy="VECTOR", finalTopK=20, evidenceBudget=8000),
        },
        request=dict(model="qwen-plus", provider="DashScope Beijing", promptVersion="rag-answer-v1",
                     temperature=0.1, retries=0, outputLimit=1024, requestBudget=12000,
                     maxEvidenceCharacters=16000, history=0, memory=0, rewrite=False),
        onlineCalls=dict(embedding=0, rerank=0, chat=len(list(RAW.glob("*.attempt")))),
        questions=questions,
    )


if __name__ == "__main__":
    result = collect()
    assert len(result["questions"]) == 10
    assert result["onlineCalls"]["chat"] == 20
    assert all(set(q["variants"]) == set("ABC") for q in result["questions"])
    (HERE / "results.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
