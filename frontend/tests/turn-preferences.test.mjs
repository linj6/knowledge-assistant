import assert from 'node:assert/strict';
import test from 'node:test';
import { createServer } from 'vite';
import { nextTick } from 'vue';

test('persists choices and snapshots optional turn request fields', async () => {
    const stored = new Map([['knowledge-assistant.detailedTrace', 'true']]);
    const originalStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
    const server = await createServer({ server: { middlewareMode: true, ws: false }, appType: 'custom' });
    try {
        Object.defineProperty(globalThis, 'localStorage', {
            configurable: true,
            value: { getItem: key => stored.get(key), setItem: (key, value) => stored.set(key, value) },
        });
        const { retrievalStrategies, useTurnPreference, useDetailedTrace, turnRequestOptions } =
            await server.ssrLoadModule('/src/trace.ts');
        const strategy = useTurnPreference('turnStrategy', retrievalStrategies);
        const rewrite = useTurnPreference('turnRewrite', ['on', 'off']);
        const detailed = useDetailedTrace();
        const requestOptions = () => turnRequestOptions(strategy.value, rewrite.value, detailed.value);
        assert.deepEqual(JSON.parse(JSON.stringify(requestOptions())), { detailedTrace: true });
        strategy.value = 'BM25';
        rewrite.value = 'off';
        const submitted = requestOptions();
        await nextTick();
        assert.equal(useTurnPreference('turnStrategy', retrievalStrategies).value, 'BM25');
        assert.equal(useTurnPreference('turnRewrite', ['on', 'off']).value, 'off');
        strategy.value = 'VECTOR';
        rewrite.value = 'on';
        assert.deepEqual(submitted, { detailedTrace: true, strategy: 'BM25', queryRewriteEnabled: false });
        assert.equal(requestOptions().queryRewriteEnabled, true);
        await nextTick();
    } finally {
        if (originalStorage) Object.defineProperty(globalThis, 'localStorage', originalStorage);
        else delete globalThis.localStorage;
        await server.close();
    }
});
