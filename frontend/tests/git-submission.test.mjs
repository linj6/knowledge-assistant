import assert from 'node:assert/strict';
import test from 'node:test';
import { submitGitItems } from '../src/git-submission.ts';

const items = ['first', 'second', 'third'].map((id) => ({
    id,
    revision: '0',
    status: 'PENDING',
}));
const connectionLost = new Error('connection lost');

test('close or unmount stops later submissions even when the current request completes', async () => {
    for (const interrupt of ['close', 'unmount']) {
        const session = new AbortController();
        const calls = [];
        await submitGitItems(
            items,
            session.signal,
            async ({ id }) => {
                calls.push(id);
                session.abort(interrupt);
            },
            async () => assert.fail('unexpected refresh'),
            () => true,
        );
        assert.deepEqual(calls, ['first']);
    }
});

test('refreshes before continuing when a newer receipt confirms the result', async () => {
    const calls = [];
    await submitGitItems(
        items,
        new AbortController().signal,
        async ({ id }) => {
            calls.push(id);
            if (id !== 'third') throw connectionLost;
        },
        async (id) => {
            calls.push('refresh ' + id);
            return {
                id,
                revision: '1',
                status: id === 'first' ? 'CREATED' : 'PENDING',
            };
        },
        () => true,
    );
    assert.deepEqual(calls, ['first', 'refresh first', 'second', 'refresh second', 'third']);
});

test('pauses when the refreshed revision still matches, then resumes from current pending items', async () => {
    const signal = new AbortController().signal;
    const calls = [];
    await assert.rejects(
        submitGitItems(
            items,
            signal,
            async ({ id }) => {
                calls.push(id);
                throw connectionLost;
            },
            async () => items[0],
            () => true,
        ),
        connectionLost,
    );
    assert.deepEqual(calls, ['first']);
    const pending = items.slice(1);
    await submitGitItems(
        pending,
        signal,
        async ({ id }) => {
            calls.push(id);
        },
        async () => assert.fail('unexpected refresh'),
        () => true,
    );
    assert.deepEqual(calls, ['first', 'second', 'third']);
});

test('closing during receipt recovery stops the sequence', async () => {
    const session = new AbortController();
    const calls = [];
    await submitGitItems(
        items,
        session.signal,
        async ({ id }) => {
            calls.push(id);
            throw connectionLost;
        },
        async (id) => {
            session.abort();
            return { id, revision: '1', status: 'CREATED' };
        },
        () => true,
    );
    assert.deepEqual(calls, ['first']);
});
