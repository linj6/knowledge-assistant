package com.lnjecit.knowledge.assistant.study.web;

import java.time.Instant;

public interface WebFetchService {
    FetchResult fetch(String url);

    record FetchResult(String requestedUrl, String content, Instant fetchedAt, int targetStatusCode) {}
}
