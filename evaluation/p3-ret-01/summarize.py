import hashlib
import json
from collections import Counter
from pathlib import Path
from statistics import mean

output = Path('evaluation/p3-ret-01')
replay = Path('.local/evaluation/p3-ret-01/replay.json')
data = json.loads(replay.read_bytes())
baseline = json.loads(Path('evaluation/p3-baseline-01b/results.json').read_bytes())
data['sourceCommit'] = '8192d098637558a89874fd9ffe6682ed0a926193'
data['replaySha256'] = hashlib.sha256(replay.read_bytes()).hexdigest()
data['contextLimits'] = {'estimatedTokens': 4000, 'characters': 16000}
data['semanticReview'] = 'PENDING_INDEPENDENT_HUMAN_REVIEW'

# 按已注入正文组合给出逐事实草案，事实顺序沿用基线审核表。
drafts = {
    'VECTOR': ['CCC','PPPP','CCCC','C','CCC','CCCCC','CC','CPC','CCC','CPC'],
    'BM25': ['PMM','MPMP','CCCP','P','CCC','CMMMC','CM','CCC','PCC','MPM'],
    'HYBRID_RRF_20': ['PCM','MPMP','CCCP','P','CCC','CMMMC','CC','CCC','CCC','CCC'],
}
states = {'C': 'COMPLETE', 'P': 'PARTIAL', 'M': 'MISSING'}
reference = data['configurations'][0]['questions']
table = [
    '| 策略 | RRF K | Final K | Final Recall | Final CEC | Context Recall | Context CEC | Final 数 | Evidence 数 | Evidence 估算 Token | 预算排除 | 语义草案 完整/部分/缺失 |',
    '| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |',
]
assert len(data['configurations']) == 16
prefixes = {}
for config in data['configurations']:
    strategy = config['strategy']
    parameters = config['parameters']
    k = parameters['finalTopK']
    rrf = parameters['rrfK']
    rows = config['questions']
    assert len(rows) == 10
    semantic = Counter()
    for i, row in enumerate(rows):
        original = reference[i]
        prior = baseline['questions'][i]
        assert row['questionId'] == original['questionId'] == prior['questionId']
        final, ctx = row['finalIds'], row['contextIds']
        assert len(final) == len(set(final)) == k
        assert ctx == [chunk for chunk in final if chunk in ctx]
        assert row['budgetExcluded'] == k - len(ctx)
        assert row['evidenceEstimatedTokens'] <= 4000 and row['evidenceCharacters'] <= 16000
        key = (strategy, rrf, row['questionId'])
        if key in prefixes:
            old_final, old_ctx = prefixes[key]
            assert final[:len(old_final)] == old_final and ctx[:len(old_ctx)] == old_ctx
        prefixes[key] = (final, ctx)
        facts = prior['aiReviewDraft']['facts']
        if set(ctx) == set(original['contextIds']):
            labels = [fact['semanticContext'] for fact in facts]
            basis = 'BASELINE_SAME_EVIDENCE_SET'
        else:
            label_key = strategy if strategy != 'HYBRID_RRF' else 'HYBRID_RRF_20'
            labels = [states[ch] for ch in drafts[label_key][i]]
            basis = 'RET01_DRAFT_CONTEXT_REVIEW'
        assert len(labels) == len(facts)
        row['semanticDraft'] = {
            'basis': basis, 'reviewedContextIds': ctx,
            'facts': [{'fact': fact['fact'], 'status': label} for fact, label in zip(facts, labels)],
        }
        semantic.update(labels)
        row['changesFromBaseline'] = {
            phase: {
                'added': [j for j in row[phase] if j not in original[phase]],
                'removed': [j for j in original[phase] if j not in row[phase]],
            } for phase in ['finalIds', 'contextIds']
        }
        row['goldIntervals'] = prior['goldIntervalIds']
    summary = {}
    for phase in ['final', 'context']:
        summary[phase+'Recall'] = mean(row['gold'][phase+'Recall'] for row in rows)
        summary[phase+'Cec'] = sum(row['gold'][phase+'Cec'] for row in rows)
    summary.update(
        finalCount=sum(len(row['finalIds']) for row in rows),
        contextCount=sum(len(row['contextIds']) for row in rows),
        evidenceEstimatedTokens=sum(row['evidenceEstimatedTokens'] for row in rows),
        budgetExcluded=sum(row['budgetExcluded'] for row in rows),
        semanticDraft=dict(semantic),
    )
    config['summary'] = summary
    sem = '/'.join(str(semantic[status]) for status in states.values())
    table.append(f"| {strategy} | {rrf if strategy == 'HYBRID_RRF' else '—'} | {k} | "
                 f"{summary['finalRecall']:.2%} | {summary['finalCec']}/10 | "
                 f"{summary['contextRecall']:.2%} | {summary['contextCec']}/10 | "
                 f"{summary['finalCount']} | {summary['contextCount']} | "
                 f"{summary['evidenceEstimatedTokens']:,} | {summary['budgetExcluded']} | {sem} |")
(output / 'results.json').write_text(json.dumps(data, ensure_ascii=False, indent=2)+'\n', encoding='utf8')
(output / 'summary.md').write_text('\n'.join(table)+'\n', encoding='utf8')
