from statistics import mean
from replay import OUT, load, save

# 每个新证据集合只评一次。C 为完整，P 为部分，M 为缺失。
REVIEW = {
    "P3-MYSQL-01": {
        "PHRASE_RRF": ("PCM", "训练稿保留 ACID，缺隔离级别体系。"),
        "VECTOR_HEAD_1": ("PCC", "训练稿与主文合并支持 ACID 和四级隔离，缺事务定义原段。"),
        "VECTOR_AND_BM25_HEAD_1": ("MPC", "主文支持四级隔离，ACID 表从一致性中途起，缺事务定义。"),
    },
    "P3-MYSQL-02": {
        "MSM_RRF": ("MPPP", "概览和阻塞实验只支持部分隔离、持久化和锁生命周期；复制块偏题。"),
        "VECTOR_HEAD_1": ("MPPP", "概览和锁等待支撑局部机制；缺 Undo 版本链与恢复流程。"),
        "VECTOR_AND_BM25_HEAD_1": ("MPPP", "复制链接占第二位，概览和阻塞实验仍只支持部分机制。"),
    },
    "P3-MYSQL-04": {
        "VECTOR_AND_BM25_HEAD_1": ("C", "隔离表支持所需事实，保留的训练稿仅给出额外练习。"),
    },
    "P3-MYSQL-08": {
        "MSM_RRF": ("CPP", "训练稿和问答提供快照读与当前读语义、混用示例，缺完整的边界推演。"),
    },
    "P3-MYSQL-09": {
        "VECTOR_HEAD_1": ("CCC", "主文及主键锁例仍覆盖范围锁、唯一全键及访问路径，原固定区间在 Final 丢失。"),
        "VECTOR_AND_BM25_HEAD_1": ("PCP", "保留块覆盖主键等值与一个扫描例，缺完整的索引路径边界。"),
    },
    "P3-MYSQL-10": {
        "MSM_RRF": ("PCP", "实测记录和锁查询示例支持部分排查步骤，缺完整的事务年龄与会话查询。"),
        "VECTOR_AND_BM25_HEAD_1": ("PCP", "证据指出阻塞会话、主键索引与处置限制，缺事务年龄查询步骤。"),
    },
}
STATES = dict(C="COMPLETE", P="PARTIAL", M="MISSING")


def main():
    results = load(OUT / "results.json")
    history = load("evaluation/p3-ret-01/results.json")["configurations"][:2]
    cross = {q["questionId"]: q for q in load("evaluation/p3-ret-05/gold.json")}
    prior_cross = load("evaluation/p3-ret-05/results.json")["runs"]
    for q in results:
        qid = q["questionId"]
        known = {}
        if qid in cross:
            for row in prior_cross:
                if row["questionId"] == qid:
                    key = frozenset(str(c["chunkId"]) for c in row["context"])
                    known[key] = dict(complete=True, basis="RET-05_CONTEXT_REVIEW",
                                      necessaryFacts=cross[qid]["necessaryFacts"])
        else:
            for config in history:
                row = next(r for r in config["questions"] if r["questionId"] == qid)
                facts = row["semanticDraft"]["facts"]
                known[frozenset(row["contextIds"])] = dict(
                    complete=all(f["status"] == "COMPLETE" for f in facts),
                    basis="RET-01_CONTEXT_DRAFT", facts=facts)
            reference = history[0]["questions"]
            facts = next(r for r in reference if r["questionId"] == qid)["semanticDraft"]["facts"]
        for arm, row in q["runs"].items():
            key = frozenset(row["stages"]["context"]["ids"])
            if key not in known:
                marks, note = REVIEW[qid][arm]
                assert len(marks) == len(facts), (qid, marks, facts)
                known[key] = dict(
                    complete=all(mark == "C" for mark in marks), basis="RET-06B_CONTEXT_DRAFT",
                    facts=[dict(fact=f["fact"], status=STATES[mark]) for f, mark in zip(facts, marks)],
                    note=note)
            row["semanticDraft"] = known[key]
            row["contextSemanticCompleteCoverage"] = int(known[key]["complete"])

    comparison = {}
    for name in results[0]["runs"]:
        runs = [q["runs"][name] for q in results]
        baseline_name = "OR_RRF" if name in ("MSM_RRF", "PHRASE_RRF") else "ARCHIVED_RRF"
        changes = {}
        for q in results:
            run, base = q["runs"][name], q["runs"][baseline_name]
            delta = {phase: round(stage["goldRecall"] - base["stages"][phase]["goldRecall"], 8)
                     for phase, stage in run["stages"].items()}
            delta["semanticComplete"] = (run["contextSemanticCompleteCoverage"]
                                         - base["contextSemanticCompleteCoverage"])
            changes[q["questionId"]] = delta
        comparison[name] = dict(
            baseline=baseline_name,
            macroRecall={phase: mean(r["stages"][phase]["goldRecall"] for r in runs)
                         for phase in runs[0]["stages"]},
            contextSemanticCompleteCount=sum(r["contextSemanticCompleteCoverage"] for r in runs),
            budgetExcluded=sum(r["budgetExcluded"] for r in runs), perQuestionDelta=changes)
    save(OUT / "results.json", results)
    save(OUT / "comparison.json", comparison)


if __name__ == "__main__":
    main()
