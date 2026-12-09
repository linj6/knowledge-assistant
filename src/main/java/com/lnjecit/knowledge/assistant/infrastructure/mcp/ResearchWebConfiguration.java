package com.lnjecit.knowledge.assistant.infrastructure.mcp;

import com.lnjecit.knowledge.assistant.infrastructure.config.ResearchMcpClients;
import com.lnjecit.knowledge.assistant.study.exploring.tool.StudyWebTools;
import com.lnjecit.knowledge.assistant.study.web.WebFetchService;
import com.lnjecit.knowledge.assistant.study.web.WebSearchService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "spring.ai.mcp.client", name = "enabled", havingValue = "true")
public class ResearchWebConfiguration {
    @Bean
    StudyWebTools studyWebTools(WebSearchService search, WebFetchService fetch) {
        return new StudyWebTools(search, fetch);
    }

    @Bean
    WebSearchService webSearchService(ResearchMcpClients clients) {
        return new BailianWebSearch(clients.webSearch());
    }

    @Bean
    WebFetchService webFetchService(ResearchMcpClients clients) {
        return new BailianWebFetch(clients.webFetch());
    }
}
