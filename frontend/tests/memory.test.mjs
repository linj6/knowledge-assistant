import assert from 'node:assert/strict';
import test from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { createServer } from 'vite';
import { ElMessage } from 'element-plus';
import { createRenderer, ssrContextKey } from 'vue';

test('Memory mutations honor eligibility and send each synchronous write once', async t => {
    const info = t.mock.method(ElMessage, 'info', () => {});
    const warning = t.mock.method(ElMessage, 'warning', () => {});
    t.mock.method(ElMessage, 'error', message => assert.fail(String(message)));
    const server = await createServer({ server: { middlewareMode: true, ws: false }, optimizeDeps: { noDiscovery: true }, appType: 'custom' });
    let app;
    const originalFetch = globalThis.fetch;
    const originalWindow = globalThis.window;
    const writes = [];
    let reads = 0;
    let memoryEnabled = true;
    let saveStatus = 'PENDING';
    let finishBackfill;
    const item = {
        id: '1', type: 'LEARNING_GOAL', content: '测试主题', keywords: null, enabled: true,
        embeddingStatus: 'PENDING', embeddingStatusConfirmed: true, operationWarning: null,
    };
    const response = data => new Response(JSON.stringify({ code: 0, message: 'ok', data }));
    try {
        const { default: Memory } = await server.ssrLoadModule('/src/views/Memory.vue');
        globalThis.window = { setTimeout, clearTimeout };
        globalThis.fetch = async (url, options) => {
            if (url.endsWith('/csrf')) return response({ headerName: 'X-CSRF', token: 'test' });
            if (options.method === 'GET') {
                reads++;
                return response(url.endsWith('/settings') ? { memoryEnabled } : [item]);
            }
            writes.push([url, options.body && JSON.parse(options.body)]);
            if (url.endsWith('/backfill')) return new Promise(resolve => { finishBackfill = resolve; });
            if (url.endsWith('/regenerate')) throw new TypeError('connection lost');
            return response({
                ...item, enabled: false, embeddingStatus: saveStatus, embeddingStatusConfirmed: saveStatus !== null,
                operationWarning: saveStatus === null ? 'MEMORY_EMBEDDING_STATUS_UNCONFIRMED' : null,
            });
        };
        let page;
        const renderer = createRenderer({ createComment: () => ({}), insert() {}, remove() {} });
        app = renderer.createApp({
            setup() {
                page = Memory.setup({}, { expose() {} });
                return () => null;
            },
        });
        app.provide(ssrContextKey, {});
        app.mount({});

        const settle = async condition => {
            for (let step = 0; step < 100 && !condition(); step++) await delay(5);
            assert.ok(condition());
        };
        await settle(() => page.canRecover(item));
        assert.equal(page.canRecover({ ...item, enabled: false }), false);
        assert.equal(page.canRecover({ ...item, embeddingStatus: 'READY' }), false);
        assert.equal(page.semanticLabel({ ...item, embeddingStatusConfirmed: false }), '状态未确认');
        page.open();
        Object.assign(page.form.value, { type: item.type, text: item.content, enabled: false });
        await page.save();
        assert.match(info.mock.calls[0].arguments[0], /记忆已保存.*待生成/);
        assert.deepEqual(writes, [['/api/v1/memories', {
            type: item.type, content: item.content, keywords: '', enabled: false,
        }]]);
        await settle(() => page.canRecover(item));
        const batch = page.backfill();
        await settle(() => !!finishBackfill);
        assert.equal(page.backfilling.value, true);
        await page.backfill();
        const result = { attemptedCount: 1, readyCount: 0, failedCount: 0, skippedCount: 0,
            unconfirmedCount: 1, remainingPendingCount: null };
        finishBackfill(response(result));
        await batch;
        assert.equal(writes.filter(([url]) => url.endsWith('/backfill')).length, 1);
        assert.deepEqual(page.backfillResult.value, result);
        await settle(() => page.canRecover(item));
        const before = reads;
        await page.recover(item);
        assert.match(warning.mock.calls[0].arguments[0], /操作结果未确认.*刷新/);
        await settle(() => reads > before);
        assert.deepEqual(writes.filter(([url]) => url.endsWith('/regenerate')),
            [['/api/v1/memories/1/embedding/regenerate', undefined]]);
        await settle(() => page.canRecover(item));
        saveStatus = 'FAILED';
        page.open(item);
        await page.save();
        assert.match(warning.mock.calls[1].arguments[0], /记忆已保存.*语义生成失败/);
        await settle(() => page.canRecover(item));
        saveStatus = null;
        page.open(item);
        await page.save();
        assert.match(warning.mock.calls[2].arguments[0], /记忆已保存.*语义状态未确认/);
        await settle(() => page.canRecover(item));
        memoryEnabled = false;
        page.refresh();
        await settle(() => page.settings.value?.memoryEnabled === false);
        assert.equal(page.canRecover(item), false);
        const writeCount = writes.length;
        await page.recover(item);
        await page.backfill();
        assert.equal(writes.length, writeCount);
    } finally {
        app?.unmount();
        globalThis.fetch = originalFetch;
        if (originalWindow === undefined) delete globalThis.window;
        else globalThis.window = originalWindow;
        await server.close();
    }
});
