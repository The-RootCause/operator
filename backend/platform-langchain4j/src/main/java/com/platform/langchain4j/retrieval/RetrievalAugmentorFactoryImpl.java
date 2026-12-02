package com.platform.langchain4j.retrieval;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.aggregator.DefaultContentAggregator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.router.DefaultQueryRouter;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class RetrievalAugmentorFactoryImpl implements RetrievalAugmentorFactory {

    @Override
    public RetrievalAugmentor create(List<ContentRetriever> retrievers, ChatModel queryCompressionModel) {
        // DefaultQueryRouter handles both the single- and multi-retriever case (it just fans the
        // query out to whichever retrievers are given), so there's no need to special-case
        // retrievers.size() == 1 the way the old CompositeContentRetriever concatenation did.
        return DefaultRetrievalAugmentor.builder()
                .queryTransformer(new CompressingQueryTransformer(queryCompressionModel))
                .queryRouter(new DefaultQueryRouter(retrievers))
                .contentAggregator(new DefaultContentAggregator())
                .build();
    }

    @Override
    public RetrievalAugmentor create(List<ContentRetriever> retrievers, ChatModel queryCompressionModel,
                                     QueryTransformer queryTransformer) {
        if (queryTransformer == null) {
            return create(retrievers, queryCompressionModel);
        }
        return DefaultRetrievalAugmentor.builder()
                .queryTransformer(queryTransformer)
                .queryRouter(new DefaultQueryRouter(retrievers))
                .contentAggregator(new DefaultContentAggregator())
                .build();
    }
}
