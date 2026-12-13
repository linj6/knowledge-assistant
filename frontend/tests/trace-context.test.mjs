import assert from 'node:assert/strict';
import test from 'node:test';
import { contextText, readContextSnapshot, readRewriteHistory } from '../src/trace-context.ts';

const read = (value) => readContextSnapshot({ value: JSON.stringify(value), truncated: false });

test('reads only injected generation payload and preserves redacted text', () => {
    const payload = {
        question: 'current',
        evidence: [{ evidenceId: 'E1', content: 'injected [REDACTED]' }],
        history: [{ question: 'previous', answer: 'reply' }],
        memory: [{ type: 'BACKGROUND', content: 'saved snapshot' }],
    };
    assert.deepEqual(read(payload), {
        state: 'ready',
        evidence: payload.evidence,
        history: payload.history,
        memory: payload.memory,
    });
    assert.deepEqual(contextText(payload.evidence[0].content), { value: 'injected [REDACTED]', truncated: false });
});

test('preserves explicitly empty context arrays', () => {
    assert.deepEqual(read({ question: 'q', evidence: [], history: [], memory: [] }), {
        state: 'ready', evidence: [], history: [], memory: [],
    });
});

test('accepts earlier payloads that omit history and memory', () => {
    assert.deepEqual(read({ question: 'q', evidence: [] }), {
        state: 'ready', evidence: [], history: undefined, memory: undefined,
    });
});

test('reports missing, truncated and invalid snapshots without guessing their contents', () => {
    assert.equal(readContextSnapshot().state, 'missing');
    assert.equal(readContextSnapshot({ value: '{"question":', truncated: true }).state, 'truncated');
    assert.equal(readContextSnapshot({ value: '{"question":[REDACTED]}', truncated: false }).state, 'invalid');
    assert.equal(read({ question: 'rewrite query', history: [] }).state, 'invalid');
    assert.equal(read(null).state, 'invalid');
    assert.equal(contextText(null), undefined);
});

test('keeps usable evidence objects in snapshot order', () => {
    const first = { evidenceId: 'E2' };
    const second = { evidenceId: 'E1' };
    assert.deepEqual(read({ question: 'q', evidence: [first, null, second] }), {
        state: 'ready', evidence: [first, second], history: undefined, memory: undefined,
    });
});

test('rejects a snapshot whose nonempty evidence array has no usable objects', () => {
    assert.deepEqual(read({ question: 'q', evidence: [null] }), { state: 'invalid' });
});

test('reads rewrite history from the user message snapshot when its body is available', () => {
    const history = [{ question: 'past [REDACTED]', answer: '' }];
    const snapshot = { value: JSON.stringify({ question: 'follow-up', history }), truncated: false };
    assert.deepEqual(readRewriteHistory(snapshot), history);
    assert.equal(readRewriteHistory({ ...snapshot, truncated: true }), undefined);
    assert.equal(readRewriteHistory(), undefined);
});
