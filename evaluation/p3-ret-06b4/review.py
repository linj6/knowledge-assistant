from statistics import mean, median

from run import CASES, OUT, RAW, digest, load, save

# 按实际 Context 正文与既有必要事实口径标注，等待独立人工确认。
DRAFT = {
    "P3-MYSQL-02": [(False, "有 ACID 概览与快照时间线，缺完整 Undo 版本链及提交恢复流程。"),
                   (False, "事务概览和训练稿保留，新增参考导航替换 RC/RR 时间线，仍缺版本链与提交恢复。")],
    "P3-MYSQL-05": [(True, "训练稿覆盖聚簇隐藏字段、Undo 版本链、Read View 可见性及 RC/RR 视图时机。")] * 2,
    "P3-MYSQL-10": [(False, "有阻塞链、事务和会话观测入口，缺完整的事务边界追溯和处置验证步骤。"),
                   (False, "保留阻塞链及观测入口，新增实测摘要但排查步骤仍不完整。")],
    "P3-MYSQL-09": [(True, "主键范围、唯一全键命中和索引访问路径共同支持必要事实。")] * 2,
    "SPRING-02": [(True, "独立提交、额外连接、日志异常及同事务保存点覆盖选择依据。")] * 2,
    "JAVA-01": [(True, "商品与库存独立提交，商品完成后 compose 运费，combine 汇合，避免 lambda 内 join。")] * 2,
}


def main():
    rows = load(OUT / "results.json")
    assert [row["questionId"] for row in rows] == CASES
    summary = {}
    archives = {}
    for row in rows:
        qid = row["questionId"]
        for (arm, result), (complete, note) in zip(row["arms"].items(), DRAFT[qid], strict=True):
            result["semanticReview"].update(complete=complete, note=note)
            base = qid + "-" + (result["reusedFrom"] or arm)
            for kind in ("request", "response", "meta"):
                path = RAW / f"{base}.{kind}.json"
                archives[path.as_posix()] = digest(path)
            assert result["inputCoverage"]["goldRecall"] == result["rerankCoverage"]["goldRecall"]
            assert result["contextCoverage"]["goldRecall"] <= result["finalCoverage"]["goldRecall"]
            assert result["rerank"]["usage"]["total_tokens"] <= 30000
    for arm in ("A", "B"):
        runs = [row["arms"][arm] for row in rows]
        summary[arm] = dict(
            meanRecall={stage: mean(r[stage + "Coverage"]["goldRecall"] for r in runs)
                        for stage in ("input", "final", "context")},
            semanticCompleteDraft=sum(r["semanticReview"]["complete"] for r in runs),
            meanCandidates=mean(r["count"] for r in runs),
            medianElapsedMs=median(r["rerank"]["elapsedMs"] for r in runs),
            inputs=sum(r["rerank"]["usage"]["total_tokens"] for r in runs),
            listPriceCny=sum(r["rerank"]["listPriceCny"] for r in runs),
            budgetExcluded=sum(r["context"]["excluded"] for r in runs))
    assert len(archives) == len(list(RAW.glob("*.request.json"))) * 3 == 36
    save(OUT / "results.json", rows)
    save(OUT / "summary.json", dict(arms=summary, rawArchives=archives, onlineCalls=12,
                                    semanticStatus="PENDING_INDEPENDENT_REVIEW"))


if __name__ == "__main__":
    main()
