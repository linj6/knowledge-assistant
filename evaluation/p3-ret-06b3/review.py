from collections import Counter
from statistics import mean
from replay import OUT, SOURCE, PHASES, load, save

# 只标注 RET-06B 从未审阅过的证据集合。键指明第一次出现的位置。
REVIEW = {
    ("P3-MYSQL-01", "A", "RRF_BM25_2"): (False, "架构概览与训练稿缺四级隔离矩阵和默认级别。"),
    ("P3-MYSQL-01", "C", "RRF"): (False, "训练稿可支撑 ACID 和四级隔离，缺事务定义的完整表达。"),
    ("P3-MYSQL-02", "C", "RRF"): (False, "锁等待和 RC/RR 例有局部支撑，缺 Undo 版本链及持久化恢复流程。"),
    ("P3-MYSQL-02", "C", "RRF_VECTOR_2"): (False, "阻塞实测和官方依据不能补齐 Undo 与提交恢复。"),
    ("P3-MYSQL-03", "A", "RRF_BM25_2"): (True, "ACID 训练纠错段与原文定义覆盖四项事实与机制。"),
    ("P3-MYSQL-04", "C", "RRF"): (True, "隔离矩阵、并发现象定义、InnoDB RR 快照与范围锁均有对应正文。"),
    ("P3-MYSQL-06", "A", "RRF_VECTOR_2"): (True, "字段解释、可见性流程和 Undo 查找支撑五项必要事实。"),
    ("P3-MYSQL-06", "C", "RRF_BM25_2"): (True, "版本链与可见性流程共同支撑五项必要事实。"),
    ("P3-MYSQL-07", "A", "RRF_VECTOR_2"): (True, "提交恢复、Undo 撤销与一致性读均有正文依据。"),
    ("P3-MYSQL-09", "A", "RRF_VECTOR_2"): (True, "范围读、唯一全键命中与访问路径均有正文依据。"),
    ("P3-MYSQL-10", "C", "RRF"): (False, "证据覆盖实测阻塞链与锁对象工具，但事务年龄与会话的完整排查步骤缺失。"),
    ("JAVA-02", "A", "RRF_BM25_2"): (True, "两块超时正文支撑线程仍占用、取消不保证中断及底层独立超时。"),
    ("JAVA-02", "C", "RRF_VECTOR_2"): (True, "两块超时正文支撑线程仍占用、取消不保证中断及底层独立超时。"),
}


def main():
    results = load(OUT / "results.json")
    prior = {q["questionId"]: q for q in load(SOURCE / "results.json")}
    for row in results["rows"]:
        qid = row["questionId"]
        known = {}
        for run in prior[qid]["runs"].values():
            ids = frozenset(run["stages"]["context"]["ids"])
            known.setdefault(ids, dict(complete=bool(run["contextSemanticCompleteCoverage"]),
                                      basis="RET-06B 同集合草案", review=run["semanticDraft"]))
        for arm, data in row["inputs"].items():
            for name, run in data["runs"].items():
                ids = frozenset(run["stages"]["context"]["ids"])
                if ids not in known:
                    complete, note = REVIEW[qid, arm, name]
                    known[ids] = dict(complete=complete, basis="RET-06B3 正文复核草案", note=note)
                run["semanticReview"] = known[ids]

    summary = {}
    for arm in ("A", "C"):
        summary[arm] = {}
        groups = dict(all=results["rows"], scored=[r for r in results["rows"] if r["vectorDistances"]],
                      exact=[r for r in results["rows"] if r["exactTerm"]],
                      cross=[r for r in results["rows"] if not r["questionId"].startswith("P3-MYSQL")])
        for group, subset in groups.items():
            summary[arm][group] = {}
            for name in ("RRF", "RRF_VECTOR_2", "RRF_BM25_2", "MINMAX"):
                if any(name not in r["inputs"][arm]["runs"] for r in subset):
                    continue
                runs = [r["inputs"][arm]["runs"][name] for r in subset]
                summary[arm][group][name] = dict(
                    count=len(runs),
                    meanRecall={p: mean(run["stages"][p]["goldRecall"] for run in runs) for p in PHASES},
                    completeSemanticDraft=sum(run["semanticReview"]["complete"] for run in runs),
                    firstLoss=dict(Counter(phase or "covered" for run in runs for phase in run["firstLoss"])),
                    budgetExcluded=sum(len(run["budgetExcluded"]) for run in runs),
                    contextOrigin={k: sum(run["contextOrigin"][k] for run in runs)
                                   for k in ("vectorOnly", "bm25Only", "shared")},
                    exactVectorContextSets=sum(set(run["stages"]["context"]["ids"]) ==
                                               set(row["vectorReference"]["contextIds"])
                                               for row, run in zip(subset, runs)))
    save(OUT / "results.json", results)
    save(OUT / "summary.json", summary)


if __name__ == "__main__":
    main()
