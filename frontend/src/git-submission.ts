export async function submitGitItems<T extends { id: string; revision: string; status: string }>(
    items: T[],
    signal: AbortSignal,
    submit: (item: T) => Promise<void>,
    refresh: (id: string) => Promise<T | undefined>,
    recover: (failure: unknown) => boolean,
) {
    for (const item of items) {
        if (signal.aborted) return;
        try {
            await submit(item);
        } catch (failure) {
            if (signal.aborted) return;
            if (!recover(failure)) throw failure;
            const receipt = await refresh(item.id);
            // 回执版本未推进时暂停，保留用户确认后继续的机会。
            if (!receipt || receipt.revision === item.revision) throw failure;
        }
    }
}
